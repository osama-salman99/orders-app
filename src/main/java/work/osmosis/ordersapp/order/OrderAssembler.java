package work.osmosis.ordersapp.order;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import work.osmosis.ordersapp.HomeZone;
import work.osmosis.ordersapp.domain.EmailCode;
import work.osmosis.ordersapp.domain.EmailCodeRepository;
import work.osmosis.ordersapp.domain.Order;
import work.osmosis.ordersapp.domain.OrderClaim;
import work.osmosis.ordersapp.domain.OrderClaimRepository;
import work.osmosis.ordersapp.domain.OrderRepository;
import work.osmosis.ordersapp.domain.ReceivedEmail;
import work.osmosis.ordersapp.domain.ReceivedEmailRepository;
import work.osmosis.ordersapp.extract.EmailExtractor;
import work.osmosis.ordersapp.extract.EmailFacts;
import work.osmosis.ordersapp.extract.Senders;
import work.osmosis.ordersapp.extract.Stage;
import work.osmosis.ordersapp.extract.TrackingNumber;
import work.osmosis.ordersapp.ingest.EmailArchive;
import work.osmosis.ordersapp.ingest.MimeReader;

/**
 * Turns emails into orders, and keeps doing it as more emails arrive about the same purchase.
 *
 * <p>The problem this solves is that one purchase produces a small scattered correspondence: a
 * confirmation from the shop, a shipping notice a day later, an update from a delivery company that
 * has never heard of the shop, and sometimes a second parcel with its own tracking. None of them is
 * a duplicate; all of them are the same order.
 *
 * <p>It happens in two steps that never mix. {@link #read} takes one email and writes down what the
 * rules make of it. {@link #regroup} then takes everything written down, has {@link OrderGrouping}
 * work out from nothing which emails belong together, and makes the stored orders match. Because the
 * second step never looks at how the orders stood before, reading all the mail again always ends in
 * the same orders.
 *
 * <p>Once the membership is settled the order is rebuilt from its emails, field by field, each field
 * taking the most recent email that actually said something about it. That is what "use the most
 * recent one" has to mean in practice — taking the newest email wholesale would blank out the total,
 * because the carrier's "we're coming Wednesday" has never heard of the price.
 */
@Service
public class OrderAssembler {

    private static final Logger log = LoggerFactory.getLogger(OrderAssembler.class);

    private final ReceivedEmailRepository emails;
    private final OrderRepository orders;
    private final OrderClaimRepository claims;
    private final EmailCodeRepository codes;
    private final EmailExtractor extractor;
    private final EmailArchive archive;
    private final MimeReader mime;
    private final SenderAnswers answers;

    public OrderAssembler(
            ReceivedEmailRepository emails,
            OrderRepository orders,
            OrderClaimRepository claims,
            EmailCodeRepository codes,
            EmailExtractor extractor,
            EmailArchive archive,
            MimeReader mime,
            SenderAnswers answers) {
        this.answers = answers;
        this.emails = emails;
        this.orders = orders;
        this.claims = claims;
        this.codes = codes;
        this.extractor = extractor;
        this.archive = archive;
        this.mime = mime;
    }

    /** Reads one email with the current rules and works the orders out again with it. */
    @Transactional
    public void process(Long emailId) {
        read(emailId);
        regroup();
    }

    /**
     * Writes down what the current rules make of one email, replacing anything a previous run said.
     * The orders are left as they are until {@link #regroup}.
     */
    @Transactional
    public void read(Long emailId) {
        ReceivedEmail email = emails.findById(emailId).orElse(null);
        if (email == null) {
            return;
        }
        EmailFacts facts = extractor.read(
                email.getSubject(),
                email.getSenderAddress(),
                email.getSenderName(),
                email.getBodyText(),
                htmlOf(email),
                OrderGrouping.sentAt(email));
        // The one thing the rules cannot know: the reader looked at mail from this sender, found
        // outside the Orders label, and said it is not about orders. Mail under the label is theirs
        // to file and is never set aside this way.
        if (facts.order() && EmailArchive.isOutside(email.getArchivePath())
                && answers.refuses(email.getSenderAddress())) {
            facts = facts.setAside("you said mail from this sender is not about orders");
        }

        email.setExtracted(
                facts.shopKey(),
                facts.shopName(),
                facts.fromCarrier(),
                joinOrderNumbers(facts.orderNumbers()),
                joinTracking(facts.tracking()),
                facts.total(),
                facts.itemSummary(),
                facts.imageUrl(),
                facts.delivery() == null ? null : facts.delivery().from(),
                facts.delivery() == null ? null : facts.delivery().to(),
                facts.stage());
        email.setExtractorVersion(EmailExtractor.VERSION);

        recordCodes(email, facts);

        if (facts.order()) {
            email.setStatus(ReceivedEmail.Status.ORDER, null);
        } else {
            email.setStatus(ReceivedEmail.Status.IGNORED, facts.ignoredBecause());
        }
        emails.save(email);
    }

    /**
     * The email's HTML, read back out of the archive.
     *
     * <p>Only the picture rule needs it, and it is fetched here rather than held in the database so
     * that the stored copy of an email stays one flattened string. A message whose archive file has
     * gone missing still extracts perfectly well from the text already stored — it just cannot show
     * a picture — so this never fails an email that would otherwise have been read.
     */
    private String htmlOf(ReceivedEmail email) {
        if (email.getArchivePath() == null || email.getArchivePath().isBlank()) {
            return null;
        }
        try {
            return mime.htmlOf(archive.read(email.getArchivePath()));
        } catch (Exception e) {
            log.debug("No archived HTML for email #{}: {}", email.getId(), e.toString());
            return null;
        }
    }

    /**
     * Works out every order again from what is written down about the emails, and makes the database
     * match. Nothing is written when nothing changed, which is the usual case for every order but one.
     *
     * <p>An order keeps its row, and with it its address and the reader's marks, through all of this:
     * the row goes to whichever new order holds most of its emails.
     *
     * @return how many emails changed order, for the log
     */
    @Transactional
    public int regroup() {
        Map<Long, Set<String>> mentioned = new HashMap<>();
        for (EmailCode code : codes.findAll()) {
            mentioned.computeIfAbsent(code.getEmailId(), id -> new TreeSet<>()).add(code.getCode());
        }
        List<OrderGrouping.Group> groups =
                OrderGrouping.of(emails.findByStatusOrderByReceivedAtDesc(ReceivedEmail.Status.ORDER), mentioned);
        Map<Long, Order> before = new TreeMap<>();
        orders.findAll().forEach(order -> before.put(order.getId(), order));
        Map<Long, OrderGrouping.Group> heirs = heirsOf(before.keySet(), groups);

        // Orders that held emails before this. One that never held any was not made from mail, and is
        // not this method's to judge.
        Set<Long> heldMail = new HashSet<>();
        groups.forEach(group -> group.emails().forEach(email -> heldMail.add(email.getOrderId())));
        List<ReceivedEmail> noLongerOrders = emails.findByOrderIdIsNotNullAndStatusNot(ReceivedEmail.Status.ORDER);
        noLongerOrders.forEach(email -> heldMail.add(email.getOrderId()));

        Map<OrderGrouping.Group, Order> rows = new LinkedHashMap<>();
        heirs.forEach((id, group) -> rows.putIfAbsent(group, before.get(id)));   // lowest id first
        for (OrderGrouping.Group group : groups) {
            if (!rows.containsKey(group)) {
                Order begun = new Order();
                fill(begun, group.emails());
                rows.put(group, orders.save(begun));
            }
        }

        int moved = 0;
        for (OrderGrouping.Group group : groups) {
            Order row = rows.get(group);
            for (Long id : cameFrom(group, before.keySet())) {
                if (!id.equals(row.getId())) {
                    carryOver(before.get(id), row, group, heirs.get(id) == group);
                }
            }
            for (ReceivedEmail email : group.emails()) {
                if (!row.getId().equals(email.getOrderId())) {
                    moved++;
                    email.setOrderId(row.getId());
                }
            }
        }
        for (ReceivedEmail email : noLongerOrders) {
            moved++;
            email.setOrderId(null);
        }

        Set<Long> kept = rows.values().stream().map(Order::getId).collect(Collectors.toSet());
        Set<Long> standing = new HashSet<>(before.keySet());
        standing.removeIf(id -> heldMail.contains(id) && !kept.contains(id));
        standing.addAll(kept);
        repointReplacements(rows, heirs, standing);
        recordClaims(rows);
        rows.forEach((group, row) -> fill(row, group.emails()));
        Set<Long> gone = before.keySet().stream()
                .filter(id -> !kept.contains(id) && heldMail.contains(id))
                .collect(Collectors.toSet());
        gone.forEach(orders::deleteById);
        long begun = kept.stream().filter(id -> !before.containsKey(id)).count();
        if (moved > 0 || !gone.isEmpty()) {
            log.info("{} email(s) changed order: {} order(s) begun, {} gone, {} made from mail",
                    moved, begun, gone.size(), kept.size());
        }
        return moved;
    }

    /** Which new order each stored one lives on in: the one holding most of its emails. */
    private static Map<Long, OrderGrouping.Group> heirsOf(Set<Long> stored, List<OrderGrouping.Group> groups) {
        Map<Long, OrderGrouping.Group> heirs = new TreeMap<>();
        Map<Long, Long> most = new HashMap<>();
        for (OrderGrouping.Group group : groups) {
            Map<Long, Long> held = group.emails().stream()
                    .map(ReceivedEmail::getOrderId)
                    .filter(id -> id != null && stored.contains(id))
                    .collect(Collectors.groupingBy(id -> id, Collectors.counting()));
            held.forEach((id, count) -> {
                if (count > most.getOrDefault(id, 0L)) {
                    most.put(id, count);
                    heirs.put(id, group);
                }
            });
        }
        return heirs;
    }

    private static Set<Long> cameFrom(OrderGrouping.Group group, Set<Long> stored) {
        return group.emails().stream()
                .map(ReceivedEmail::getOrderId)
                .filter(id -> id != null && stored.contains(id))
                .collect(Collectors.toCollection(TreeSet::new));
    }

    /**
     * Takes along what no email will ever repeat, when emails of one order turn out to belong to
     * another: what the reader said about it, and what the carrier's tracking page answered.
     *
     * @param whole true when the order it comes from lives on in this one, false when that order only
     *     lost some of its emails to it. Then a mark counts only if it was made after those emails,
     *     because only then was the reader talking about them too.
     */
    private static void carryOver(Order source, Order target, OrderGrouping.Group group, boolean whole) {
        Instant began = OrderGrouping.sentAt(group.emails().get(0));
        // The earlier mark wins, being when the reader first said so.
        if (covers(source.getMarkedDeliveredAt(), began, whole)
                && earlier(source.getMarkedDeliveredAt(), target.getMarkedDeliveredAt())) {
            target.setMarkedDeliveredAt(source.getMarkedDeliveredAt());
        }
        if (covers(source.getMarkedNotDeliveredAt(), began, whole)
                && earlier(source.getMarkedNotDeliveredAt(), target.getMarkedNotDeliveredAt())) {
            target.setMarkedNotDeliveredAt(source.getMarkedNotDeliveredAt());
        }
        if (covers(source.getDismissedAt(), began, whole)
                && earlier(source.getDismissedAt(), target.getDismissedAt())) {
            target.setDismissedAt(source.getDismissedAt());
        }
        // Kept from whichever row looked it up last; the next lookup replaces it anyway.
        if (later(source.getCarrierCheckedAt(), target.getCarrierCheckedAt())) {
            target.setCarrierTracking(source.getCarrierFrom(), source.getCarrierTo(), source.getCarrierWindow(),
                    source.getCarrierNote(), source.getCarrierDeliveredAt(), source.isCarrierAtPickupPoint(),
                    source.getCarrierCheckedAt());
            target.setCarrierSteps(source.getCarrierSteps());
        }
        if (whole && target.getReplacedByOrderId() == null) {
            target.setReplacedByOrderId(source.getReplacedByOrderId());
        }
    }

    private static boolean covers(Instant mark, Instant began, boolean whole) {
        return mark != null && (whole || began == null || mark.isAfter(began));
    }

    /**
     * Tells every order that the reader said was made good by another one where that other one went.
     * A link to a row that no longer exists would keep the order holding it off the list of
     * outstanding orders for a reason nobody could see, and an order cannot have been replaced by the
     * order it now is.
     */
    private static void repointReplacements(
            Map<OrderGrouping.Group, Order> rows, Map<Long, OrderGrouping.Group> heirs, Set<Long> standing) {
        for (Order row : rows.values()) {
            Long points = row.getReplacedByOrderId();
            if (points == null) {
                continue;
            }
            if (!standing.contains(points)) {
                points = heirs.containsKey(points) ? rows.get(heirs.get(points)).getId() : null;
            }
            row.setReplacedByOrderId(row.getId().equals(points) ? null : points);
        }
    }

    /** Keeps the stored claims exactly what the emails say now, with nothing left from earlier rules. */
    private void recordClaims(Map<OrderGrouping.Group, Order> rows) {
        Map<String, Long> wanted = new LinkedHashMap<>();
        rows.forEach((group, row) -> group.claims().forEach(claim -> wanted.put(claim, row.getId())));
        for (OrderClaim stored : claims.findAll()) {
            Long order = wanted.remove(stored.getClaim());
            if (order == null) {
                claims.delete(stored);
            } else if (!order.equals(stored.getOrderId())) {
                stored.setOrderId(order);
            }
        }
        wanted.forEach((claim, order) -> claims.save(new OrderClaim(claim, order)));
    }

    /** Replaces what this email was last understood to have mentioned in passing. */
    private void recordCodes(ReceivedEmail email, EmailFacts facts) {
        codes.deleteByEmailId(email.getId());
        if (!facts.order() || facts.fromCarrier() || facts.shopKey() == null) {
            return;
        }
        for (String code : facts.unlabelledCodes()) {
            codes.save(new EmailCode(facts.shopKey(), code, email.getId()));
        }
    }

    /** Whether the mark being kept is one the reader made, and made first. */
    private static boolean earlier(Instant candidate, Instant existing) {
        return candidate != null && (existing == null || candidate.isBefore(existing));
    }

    private static boolean later(Instant candidate, Instant existing) {
        return candidate != null && (existing == null || candidate.isAfter(existing));
    }

    /** Works one order out again from its emails, after something besides them changed. */
    @Transactional
    public void rebuild(Long orderId) {
        Order order = orders.findById(orderId).orElse(null);
        List<ReceivedEmail> belonging = new ArrayList<>(emails.findByOrderIdOrderBySentAtAscIdAsc(orderId));
        if (order == null || belonging.isEmpty()) {
            return;
        }
        belonging.sort(OrderGrouping.AS_SENT);
        fill(order, belonging);
        orders.save(order);
    }

    /**
     * Rewrites an order from the emails that belong to it. Each field takes its value from the most
     * recent email that stated one, so a carrier's update can move the delivery date forward without
     * erasing the price the confirmation carried.
     */
    private void fill(Order order, List<ReceivedEmail> belonging) {
        List<ReceivedEmail> newestFirst = new ArrayList<>(belonging);
        Collections.reverse(newestFirst);

        ReceivedEmail shopEmail = OrderGrouping.shopEmail(belonging);
        order.setShopKey(shopEmail.getShopKey());
        order.setShopName(shopEmail.getShopName());
        // What was bought, taken from the earliest email that actually listed it — that is the
        // confirmation, and the shipping updates that follow only ever say "your order". A subject
        // line is never used as a fallback: "Your order is successful" is the shop talking about the
        // order rather than naming anything, and a row that says it tells you less than a blank one.
        order.setTitle(belonging.stream()
                .map(ReceivedEmail::getItemSummary)
                .filter(summary -> summary != null && !summary.isBlank())
                .findFirst()
                .orElse(null));
        order.setOrderNumber(OrderGrouping.firstOrderNumber(belonging));
        order.setTotal(latest(newestFirst, ReceivedEmail::getTotal));
        // The picture, from the earliest email that showed one — the same email the item list came
        // from, so the row's words and its picture describe the same thing. A later email showing a
        // different product would be one of several in the order, and quietly swapping the picture
        // for it would make the row look like it had changed into something else.
        order.setImageUrl(belonging.stream()
                .map(ReceivedEmail::getImageUrl)
                .filter(url -> url != null && !url.isBlank())
                .findFirst()
                .orElse(null));

        Stage stage = OrderGrouping.stageFrom(belonging);
        order.setStage(stage);

        // The delivery date, from the most recent email that stated one. An order a shop has said
        // arrived is the exception: it takes the date from the email that said so, because the
        // estimate made a week earlier is not when it turned up, and leaving that estimate in place
        // put delivered orders in next week's part of a timeline sorted by delivery date.
        ReceivedEmail withDate = stage == Stage.DELIVERED
                ? newestFirst.stream()
                        .filter(e -> e.getStage() == Stage.DELIVERED && e.getExpectedFrom() != null)
                        .findFirst()
                        .orElse(null)
                : null;
        if (withDate == null) {
            withDate = newestFirst.stream().filter(e -> e.getExpectedFrom() != null).findFirst().orElse(null);
        }
        order.setExpectedFrom(withDate == null ? null : withDate.getExpectedFrom());
        order.setExpectedTo(withDate == null ? null : withDate.getExpectedTo());
        order.setDeliveryDateAssumed(withDate == null);

        // What the carrier's own tracking said, which is newer than any email: PostNL never puts
        // the day in its mails, and a shop's estimate is made before the parcel is even sorted. It
        // is not allowed to undo a return or a cancellation, which are the shop's last word.
        if (stage != Stage.RETURNED && stage != Stage.CANCELLED) {
            if (order.getCarrierDeliveredAt() != null) {
                stage = Stage.DELIVERED;
                LocalDate day = dayOf(order.getCarrierDeliveredAt());
                order.setExpectedFrom(day);
                order.setExpectedTo(day);
                order.setDeliveryDateAssumed(false);
            } else {
                // Waiting at a pickup point is not delivered, whatever an email called it.
                if (order.isCarrierAtPickupPoint()
                        && (stage.rank() < Stage.READY_FOR_PICKUP.rank() || stage == Stage.DELIVERED)) {
                    stage = Stage.READY_FOR_PICKUP;
                }
                if (order.getCarrierFrom() != null && !stage.finished()) {
                    order.setExpectedFrom(order.getCarrierFrom());
                    order.setExpectedTo(order.getCarrierTo() == null ? order.getCarrierFrom() : order.getCarrierTo());
                    order.setDeliveryDateAssumed(false);
                }
            }
            order.setStage(stage);
        }

        order.setFirstEmailAt(OrderGrouping.sentAt(belonging.get(0)));
        order.setLastEmailAt(OrderGrouping.sentAt(newestFirst.get(0)));
        order.setEmailCount(belonging.size());

        LocalDate lastDay = dayOf(order.getLastEmailAt());
        // The carrier can close an order after its last email, and that day is when it closed.
        if (order.getCarrierDeliveredAt() != null && dayOf(order.getCarrierDeliveredAt()).isAfter(lastDay)) {
            lastDay = dayOf(order.getCarrierDeliveredAt());
        }
        LocalDate sortOn = order.getExpectedFrom() != null ? order.getExpectedFrom() : lastDay;
        // An order that is over cannot still be arriving. Where a stale estimate outlives the email
        // that closed the order, the day it closed is the truthful place for it in the timeline.
        if (stage.finished() && sortOn.isAfter(lastDay)) {
            sortOn = lastDay;
        }
        order.setSortDate(sortOn);
        order.setInQuestion(belonging.stream().allMatch(this::asksTheReader));
    }

    /**
     * Whether this email, on its own, leaves it open that its order is an order at all.
     *
     * <p>Mail under the Orders label was put there on purpose and is never doubted. Mail found
     * outside it is caught by a few words in its subject, and those catch a receipt for a train
     * ticket as readily as a parcel. So an order made only of such mail is shown with a question
     * until something vouches for the sender: the rules name it as a shop or a carrier, mail from
     * the same shop already sits under the label, or the reader has said yes to it.
     */
    boolean asksTheReader(ReceivedEmail email) {
        if (!EmailArchive.isOutside(email.getArchivePath()) || email.isFromCarrier()) {
            return false;
        }
        String sender = email.getSenderAddress();
        if (Senders.isKnown(sender) || answers.trusts(sender)) {
            return false;
        }
        return email.getShopKey() == null
                || !emails.labelledMailFrom(email.getShopKey(), ReceivedEmail.Status.ORDER);
    }

    /** Reads every email found outside the Orders label again, after the reader answered about a sender. */
    @Transactional
    public void readOutsideMailAgain() {
        for (ReceivedEmail email : emails.foundOutside()) {
            read(email.getId());
        }
        regroup();
    }

    /**
     * Where an order stands after one more email; see {@link OrderGrouping#advance}. Public so the
     * order page can say what each email changed by the very same rule that decided the order's state.
     */
    public static Stage advance(Stage current, Stage said) {
        return OrderGrouping.advance(current, said);
    }

    private String latest(List<ReceivedEmail> newestFirst, java.util.function.Function<ReceivedEmail, String> field) {
        return newestFirst.stream().map(field).filter(v -> v != null && !v.isBlank()).findFirst().orElse(null);
    }

    private LocalDate dayOf(Instant instant) {
        return instant.atZone(HomeZone.get()).toLocalDate();
    }

    private static String joinOrderNumbers(Set<String> numbers) {
        return numbers.isEmpty() ? null : String.join(" ", numbers);
    }

    private static String joinTracking(Set<TrackingNumber> tracking) {
        return tracking.isEmpty()
                ? null
                : tracking.stream().map(t -> t.carrier() + ":" + t.number()).collect(Collectors.joining(" "));
    }

    /** Reads the tracking numbers back out of an email row, for the detail page. */
    public static List<TrackingNumber> parseTracking(String stored) {
        if (stored == null || stored.isBlank()) {
            return List.of();
        }
        List<TrackingNumber> result = new ArrayList<>();
        for (String part : stored.split(" ")) {
            String[] halves = part.split(":", 2);
            if (halves.length == 2) {
                result.add(new TrackingNumber(halves[0], halves[1]));
            }
        }
        return result;
    }
}

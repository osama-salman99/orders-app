package work.osmosis.ordersapp.order;

import java.time.LocalDate;
import work.osmosis.ordersapp.HomeZone;
import java.time.ZoneId;
import java.util.ArrayList;
import work.osmosis.ordersapp.HomeZone;
import java.util.Comparator;
import java.util.LinkedHashSet;
import work.osmosis.ordersapp.HomeZone;
import java.util.List;
import java.util.Objects;
import work.osmosis.ordersapp.HomeZone;
import java.util.Set;
import java.util.stream.Collectors;
import work.osmosis.ordersapp.HomeZone;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import work.osmosis.ordersapp.HomeZone;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import work.osmosis.ordersapp.HomeZone;
import work.osmosis.ordersapp.domain.EmailCode;
import work.osmosis.ordersapp.domain.EmailCodeRepository;
import work.osmosis.ordersapp.HomeZone;
import work.osmosis.ordersapp.domain.Order;
import work.osmosis.ordersapp.domain.OrderClaim;
import work.osmosis.ordersapp.HomeZone;
import work.osmosis.ordersapp.domain.OrderClaimRepository;
import work.osmosis.ordersapp.domain.OrderRepository;
import work.osmosis.ordersapp.HomeZone;
import work.osmosis.ordersapp.domain.ReceivedEmail;
import work.osmosis.ordersapp.domain.ReceivedEmailRepository;
import work.osmosis.ordersapp.HomeZone;
import work.osmosis.ordersapp.extract.EmailExtractor;
import work.osmosis.ordersapp.extract.EmailFacts;
import work.osmosis.ordersapp.HomeZone;
import work.osmosis.ordersapp.extract.Senders;
import work.osmosis.ordersapp.extract.Stage;
import work.osmosis.ordersapp.HomeZone;
import work.osmosis.ordersapp.extract.StageRules;
import work.osmosis.ordersapp.extract.TrackingNumber;
import work.osmosis.ordersapp.HomeZone;
import work.osmosis.ordersapp.ingest.EmailArchive;
import work.osmosis.ordersapp.ingest.MimeReader;
import work.osmosis.ordersapp.HomeZone;

/**
 * Turns emails into orders, and keeps doing it as more emails arrive about the same purchase.
 *
 * <p>The problem this solves is that one purchase produces a small scattered correspondence: a
 * confirmation from the shop, a shipping notice a day later, an update from a delivery company that
 * has never heard of the shop, and sometimes a second parcel with its own tracking. None of them is
 * a duplicate; all of them are the same order.
 *
 * <p>So nothing is keyed on a single field. Every email states whatever it can about which order it
 * belongs to — see {@link OrderClaim} — and emails that share any statement are the same order.
 * Because that is a transitive relation, an email can arrive that merges two orders previously
 * thought separate, and this handles that by moving the smaller into the larger rather than
 * pretending it cannot happen: a carrier's notice quoting two tracking numbers does exactly it.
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

    /** Reads one email with the current rules and files it, replacing anything a previous run said. */
    @Transactional
    public void process(Long emailId) {
        ReceivedEmail email = emails.findById(emailId).orElse(null);
        if (email == null) {
            return;
        }
        Long previousOrderId = email.getOrderId();
        EmailFacts facts = extractor.read(
                email.getSubject(),
                email.getSenderAddress(),
                email.getSenderName(),
                email.getBodyText(),
                htmlOf(email),
                email.getSentAt());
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

        if (!facts.order()) {
            email.setStatus(ReceivedEmail.Status.IGNORED, facts.ignoredBecause());
            email.setOrderId(null);
        } else {
            email.setStatus(ReceivedEmail.Status.ORDER, null);
            Long orderId = attach(email, facts);
            email.setOrderId(orderId);
        }
        emails.save(email);

        // The email may have moved, which can leave its old order without a reason to exist.
        if (previousOrderId != null && !previousOrderId.equals(email.getOrderId())) {
            rebuild(previousOrderId);
        }
        if (email.getOrderId() != null) {
            rebuild(email.getOrderId());
        }
        // Mail from this shop under the Orders label vouches for what was found outside it, so an
        // order of the same shop that was waiting for the reader's answer no longer needs one.
        if (facts.order() && !EmailArchive.isOutside(email.getArchivePath()) && facts.shopKey() != null) {
            for (Order asked : orders.findByInQuestionTrue()) {
                if (facts.shopKey().equals(asked.getShopKey()) && !asked.getId().equals(email.getOrderId())) {
                    rebuild(asked.getId());
                }
            }
        }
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
     * Finds the order this email belongs to, creating one or merging several as needed, and records
     * every identity the email claims so the next email can find its way here too.
     */
    private Long attach(ReceivedEmail email, EmailFacts facts) {
        Set<String> wanted = claimsOf(email, facts);
        Set<String> lookFor = new LinkedHashSet<>(wanted);
        lookFor.addAll(alsoAnswersTo(facts));
        List<OrderClaim> existing = claims.findByClaimIn(lookFor);
        Set<Long> matched = existing.stream().map(OrderClaim::getOrderId).collect(Collectors.toCollection(LinkedHashSet::new));
        matched.addAll(ordersThatMentioned(email, facts));
        matched.addAll(ordersSharingTheCarriersReference(facts));
        Long home = null;
        if (onlyItsOwn(email, matched)) {
            home = openOrderOfTheShop(email);
            if (home == null && wanted.stream().allMatch(claim -> claim.startsWith("solo:"))) {
                home = theOrderJustPlaced(email, facts);
            }
            if (home == null && wanted.stream().allMatch(claim -> claim.startsWith("solo:"))) {
                home = theOrderUnderWay(email, facts);
            }
            if (home == null && wanted.stream()
                    .allMatch(claim -> claim.startsWith("solo:") || claim.startsWith("track:"))) {
                home = theReturnJustRegistered(email, facts, wanted);
            }
            if (home == null) {
                home = theOrderThisInvoiceIsFor(email, facts, wanted);
            }
        }
        if (home == null) {
            home = theOrderWaitingForThisParcel(email, facts, wanted, matched);
        }
        if (home == null) {
            home = theDeliveryThisWasBoughtAt(email, facts, matched);
        }
        if (home != null) {
            matched.add(home);
        }

        Long target;
        if (matched.isEmpty()) {
            Order order = new Order();
            order.setShopKey(facts.shopKey());
            order.setShopName(facts.shopName());
            target = orders.save(order).getId();
        } else {
            // The oldest surviving order wins, so an order keeps the identity it was first given.
            target = matched.stream().min(Comparator.naturalOrder()).orElseThrow();
            for (Long other : matched) {
                if (!other.equals(target)) {
                    mergeInto(other, target);
                }
            }
        }
        Set<String> alreadyRecorded =
                claims.findByOrderId(target).stream().map(OrderClaim::getClaim).collect(Collectors.toSet());
        for (String claim : wanted) {
            if (!alreadyRecorded.contains(claim)) {
                claims.save(new OrderClaim(claim, target));
            }
        }
        return target;
    }

    /** Everything this email says about which order it is. */
    private Set<String> claimsOf(ReceivedEmail email, EmailFacts facts) {
        Set<String> result = new LinkedHashSet<>();
        for (TrackingNumber tracking : facts.tracking()) {
            result.add("track:" + tracking.number());
        }
        // A carrier's reference is claimed under the carrier's own name, and a shop's under the
        // shop's. Keeping the two apart is the point: the carrier does not say which shop it is
        // delivering for, so its number can never be allowed to match a shop's number of the same
        // digits. What it can and should match is the carrier's own other messages about the same
        // parcel, and that is worth having — DPD announces a consignment, promises a time slot for
        // it the next morning and quotes the same reference both times, and without this those sat
        // on the page as two separate half-known parcels. Where a carrier reuses the shop's own
        // long number, ordersSharingTheCarriersReference finds the shop's order without this claim.
        for (String number : facts.orderNumbers()) {
            result.add("order:" + facts.shopKey() + ":" + number);
        }
        if (result.isEmpty()) {
            // Nothing to tie this to anything else. It still deserves to be an order of its own —
            // plenty of confirmations state neither a number nor a parcel — so it gets an identity
            // only it can ever hold.
            result.add("solo:" + email.getId());
        }
        return result;
    }

    /**
     * The claims this email should <em>find</em> without holding them itself.
     *
     * <p>An email that merely mentions a code looks for an order that states the same number
     * plainly. It does not claim the code itself, because a code it never labelled is not something
     * it is entitled to speak for.
     *
     * <p>bol is the case in hand: its confirmation says "Bestelnummer: X123Y45Z67" and its shipping
     * notice ends with the same string alone under a satisfaction survey. Before this they were two
     * orders sitting next to each other.
     */
    private static Set<String> alsoAnswersTo(EmailFacts facts) {
        Set<String> result = new LinkedHashSet<>();
        if (facts.fromCarrier()) {
            return result;
        }
        for (String code : facts.unlabelledCodes()) {
            result.add("order:" + facts.shopKey() + ":" + code);
        }
        return result;
    }

    /**
     * The orders a delivery company's reference is the same as, though it is filed under the
     * carrier's name.
     *
     * <p>A carrier's reference is kept apart from shops' numbers in {@link #claimsOf}, because the
     * carrier never says whose parcel it is. But some carriers simply reuse a number the shop already
     * gave: Budbee's "Order nummer" is the parcel number bol quoted in its own pick-up email, and a
     * carrier may as well quote the shop's order number. When the very same long reference turns up
     * on both sides it is one parcel, and the two belong together whichever email came first.
     *
     * <p>Only references of eight characters or more with a digit in them are matched across: a short
     * number is too easily the same by chance. A shop's number is matched only against a carrier's,
     * never against another shop's.
     */
    private Set<Long> ordersSharingTheCarriersReference(EmailFacts facts) {
        Set<Long> result = new LinkedHashSet<>();
        if (facts.shopKey() == null) {
            return result;
        }
        Set<String> numbers = new LinkedHashSet<>(facts.orderNumbers());
        if (!facts.fromCarrier()) {
            facts.tracking().forEach(tracking -> numbers.add(tracking.number()));
        }
        for (String number : numbers) {
            if (number.length() < 8 || number.chars().noneMatch(Character::isDigit)) {
                continue;
            }
            for (OrderClaim claim : claims.findByClaimEndingWith(":" + number)) {
                String text = claim.getClaim();
                if (!text.equals("track:" + number) && !text.startsWith("order:")) {
                    continue;
                }
                String key = text.startsWith("order:")
                        ? text.substring("order:".length(), text.length() - number.length() - 1)
                        : null;
                boolean carriersSide = key != null && Senders.isCarrierKey(key);
                // A carrier's reference may meet a parcel number or any order number; a shop's
                // numbers may only meet a carrier's reference.
                if (facts.fromCarrier() ? (key == null || !key.equals(facts.shopKey())) : carriersSide) {
                    result.add(claim.getOrderId());
                }
            }
        }
        return result;
    }

    /**
     * The other half of the same question, for when the messages arrive the other way round.
     *
     * <p>{@link #alsoAnswersTo} only works if the email stating the number plainly was filed first.
     * When the shipping notice comes first it is filed knowing nothing, so the confirmation that
     * follows has to go looking: it asks whether any earlier email of this shop quietly mentioned
     * the number it states, and adopts that email's order if one did.
     *
     * <p>Only labelled numbers are ever used to search. A code is never matched against another
     * code, which is what keeps a constant printed in every one of a shop's emails from joining
     * them all together, which would weld every takeaway order of one shop into one.
     */
    private Set<Long> ordersThatMentioned(ReceivedEmail email, EmailFacts facts) {
        if (facts.fromCarrier() || facts.orderNumbers().isEmpty() || facts.shopKey() == null) {
            return Set.of();
        }
        return codes.findByShopKeyAndCodeIn(facts.shopKey(), facts.orderNumbers()).stream()
                .filter(code -> !code.getEmailId().equals(email.getId()))
                .map(code -> emails.findById(code.getEmailId()).map(ReceivedEmail::getOrderId).orElse(null))
                .filter(Objects::nonNull)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /** Whether every order found so far is one this email alone makes up — or there are none. */
    private boolean onlyItsOwn(ReceivedEmail email, Set<Long> matched) {
        for (Long orderId : matched) {
            boolean others = emails.findByOrderIdOrderBySentAtAscIdAsc(orderId).stream()
                    .anyMatch(other -> !other.getId().equals(email.getId()));
            if (others) {
                return false;
            }
        }
        return true;
    }

    /**
     * The order a shipping service's notice is most likely about, when it shares nothing with any.
     *
     * <p>Sendcloud and MyParcel send a shop's "ready to ship" under their own reference, not the
     * shop's: a shop's order 1234-1234567 came back as "Jouw order B23456", with a
     * tracking number no other email had mentioned. Nothing ties the two together except that it is
     * the same shop, days apart, and the shop's order has no parcel yet. So that is the rule: the
     * latest unfinished order of that shop from the last 30 days that is still waiting for a tracking
     * number. A second parcel of a shop already being tracked stays an order of its own.
     */
    private Long openOrderOfTheShop(ReceivedEmail email) {
        if (!Senders.sendsForShops(email.getSenderAddress()) || email.getSentAt() == null) {
            return null;
        }
        String shop = Senders.compact(email.getShopName());
        if (shop.isEmpty()) {
            return null;
        }
        java.time.Instant since = email.getSentAt().minus(java.time.Duration.ofDays(30));
        return orders.findAll().stream()
                .filter(order -> !order.getId().equals(email.getOrderId()))
                .filter(order -> order.getStage() == null || !order.getStage().finished())
                .filter(order -> order.getFirstEmailAt() != null
                        && !order.getFirstEmailAt().isBefore(since)
                        && !order.getFirstEmailAt().isAfter(email.getSentAt()))
                .filter(order -> shop.equals(Senders.compact(order.getShopName()))
                        || shop.equals(Senders.compact(labelOf(order.getShopKey()))))
                .filter(order -> claims.findByOrderId(order.getId()).stream()
                        .noneMatch(claim -> claim.getClaim().startsWith("track:")))
                .max(Comparator.comparing(Order::getFirstEmailAt))
                .map(Order::getId)
                .orElse(null);
    }

    /**
     * The order a shop's numberless follow-up is about, when it comes straight after one.
     *
     * <p>Many shops send a second note minutes after the confirmation — "Thank you for your order!",
     * "Your package is shipping tomorrow" — that names neither the order nor a parcel. On its own it
     * became an order of its own, a blank twin of the real one next to it. So it joins the shop's
     * order with a number that began in the three hours before it, but only when there is exactly
     * one: two orders placed at the same shop that close together leave it on its own, because
     * nothing says which of the two it is about.
     */
    private Long theOrderJustPlaced(ReceivedEmail email, EmailFacts facts) {
        if (facts.fromCarrier() || facts.shopKey() == null || email.getSentAt() == null) {
            return null;
        }
        java.time.Instant since = email.getSentAt().minus(java.time.Duration.ofHours(3));
        List<Long> candidates = orders.findAll().stream()
                .filter(order -> !order.getId().equals(email.getOrderId()))
                .filter(order -> facts.shopKey().equals(order.getShopKey()))
                .filter(order -> order.getOrderNumber() != null)
                .filter(order -> order.getFirstEmailAt() != null
                        && !order.getFirstEmailAt().isBefore(since)
                        && !order.getFirstEmailAt().isAfter(email.getSentAt()))
                .map(Order::getId)
                .toList();
        return candidates.size() == 1 ? candidates.get(0) : null;
    }

    /**
     * The other half of a return the shop confirmed in two emails at once.
     *
     * <p>IKEA confirms a return with "IKEA order return confirmation", which names no order and no
     * parcel, and a minute or two later sends "Your return has been registered" with only the
     * PostNL label for it. Each became a return of its own, so one return showed twice. Such a
     * return email joins the shop's return begun within ten minutes of it when one of the two has
     * the parcel and the other has not, neither names an order, and there is exactly one.
     */
    private Long theReturnJustRegistered(ReceivedEmail email, EmailFacts facts, Set<String> wanted) {
        if (facts.stage() != Stage.RETURNED || facts.fromCarrier() || facts.shopKey() == null
                || email.getSentAt() == null) {
            return null;
        }
        boolean hasParcel = wanted.stream().anyMatch(claim -> claim.startsWith("track:"));
        java.time.Instant sent = email.getSentAt();
        java.time.Duration near = java.time.Duration.ofMinutes(10);
        List<Long> candidates = orders.findAll().stream()
                .filter(order -> !order.getId().equals(email.getOrderId()))
                .filter(order -> order.getReplacedByOrderId() == null)
                .filter(order -> facts.shopKey().equals(order.getShopKey()))
                .filter(order -> order.getOrderNumber() == null && order.getStage() == Stage.RETURNED)
                .filter(order -> order.getFirstEmailAt() != null
                        && java.time.Duration.between(order.getFirstEmailAt(), sent).abs().compareTo(near) <= 0)
                .filter(order -> hasParcel != claims.findByOrderId(order.getId()).stream()
                        .anyMatch(claim -> claim.getClaim().startsWith("track:")))
                .map(Order::getId)
                .toList();
        return candidates.size() == 1 ? candidates.get(0) : null;
    }

    /**
     * The order a shop's numberless news about the delivery is about.
     *
     * <p>Some shops write "Your order is on its way", "Your order is ready to be picked up" or "Your
     * order was delivered" with neither the order number nor the parcel in them, and a pre-order note
     * that the thing will ship in April is the same. Each would be an order of its own beside the real
     * one, which never heard its parcel had moved. So such an email joins the
     * shop's order that was under way when it was sent: begun in the 30 days before, known by a
     * number or a parcel, and not yet delivered, returned or cancelled by then. "Delivered" is only
     * believed of an order that was out for delivery or waiting at a pickup point, so an in-store
     * receipt (a "kassabon", read as delivered) never lands on a parcel still travelling. Two
     * orders under way at once leave it on its own.
     */
    private Long theOrderUnderWay(ReceivedEmail email, EmailFacts facts) {
        Stage said = facts.stage();
        boolean news = said == Stage.PROCESSING || said == Stage.SHIPPED || said == Stage.OUT_FOR_DELIVERY
                || said == Stage.READY_FOR_PICKUP || said == Stage.DELIVERED;
        if (!news || facts.fromCarrier() || facts.shopKey() == null || email.getSentAt() == null) {
            return null;
        }
        java.time.Instant sent = email.getSentAt();
        java.time.Instant since = sent.minus(java.time.Duration.ofDays(30));
        List<Long> candidates = orders.findAll().stream()
                .filter(order -> !order.getId().equals(email.getOrderId()))
                .filter(order -> order.getReplacedByOrderId() == null)
                .filter(order -> facts.shopKey().equals(order.getShopKey()))
                .filter(order -> order.getFirstEmailAt() != null
                        && !order.getFirstEmailAt().isBefore(since)
                        && !order.getFirstEmailAt().isAfter(sent))
                .filter(order -> order.getOrderNumber() != null
                        || claims.findByOrderId(order.getId()).stream()
                                .anyMatch(claim -> claim.getClaim().startsWith("track:")))
                .filter(order -> {
                    Stage then = Stage.UNKNOWN;
                    for (ReceivedEmail earlier : emails.findByOrderIdOrderBySentAtAscIdAsc(order.getId())) {
                        if (earlier.getSentAt() != null && earlier.getSentAt().isBefore(sent)
                                && !earlier.getId().equals(email.getId())) {
                            then = advance(then, earlier.getStage());
                        }
                    }
                    if (then.finished()) {
                        return false;
                    }
                    return said != Stage.DELIVERED
                            || then == Stage.OUT_FOR_DELIVERY || then == Stage.READY_FOR_PICKUP;
                })
                .map(Order::getId)
                .toList();
        return candidates.size() == 1 ? candidates.get(0) : null;
    }

    /**
     * The order a shop's shipping notice is about, when it brings the parcel and leaves out the
     * order. The shop may have sent it itself or through a shipping service.
     *
     * <p>A shop may confirm an order under its number and then have MyParcel send "Track &amp; Trace"
     * with the PostNL barcode and no order number at all. The barcode ties that mail to PostNL's
     * messages about the parcel, and nothing ties either to the purchase: one purchase stands on the
     * page twice, once as an order that never moved and once as a parcel from nowhere. So such a notice
     * joins the shop's order that was still waiting for a parcel when it was sent: begun in the 30
     * days before, known by a number, with no parcel of its own yet and not finished by then. Exactly
     * one, or it stays where it is.
     *
     * <p>Unlike the joins above, this one is also tried when the parcel already has company, because
     * the carrier's mail about it usually has: on a re-read the notice and the carrier's messages
     * are already one order. That company may only be the carrier's. A parcel that some shop's mail
     * has already spoken for is left alone. This is also why a shipping service's notice is taken
     * here although {@link #openOrderOfTheShop} exists for it: that join is only tried for an email
     * with no company at all, so a notice once filed with the carrier's mail was never looked at
     * again, and such a purchase stayed in two halves on every re-read.
     */
    private Long theOrderWaitingForThisParcel(
            ReceivedEmail email, EmailFacts facts, Set<String> wanted, Set<Long> matched) {
        Stage said = facts.stage();
        boolean sending = said == Stage.PROCESSING || said == Stage.SHIPPED || said == Stage.OUT_FOR_DELIVERY
                || said == Stage.READY_FOR_PICKUP;
        if (!sending || facts.fromCarrier() || facts.shopKey() == null || email.getSentAt() == null) {
            return null;
        }
        boolean bringsAParcel = wanted.stream().anyMatch(claim -> claim.startsWith("track:"));
        boolean namesAnOrder = wanted.stream().anyMatch(claim -> claim.startsWith("order:"));
        if (!bringsAParcel || namesAnOrder) {
            return null;
        }
        for (Long found : matched) {
            boolean spokenFor = emails.findByOrderIdOrderBySentAtAscIdAsc(found).stream()
                    .anyMatch(other -> !other.getId().equals(email.getId()) && !other.isFromCarrier());
            if (spokenFor) {
                return null;
            }
        }
        java.time.Instant sent = email.getSentAt();
        java.time.Instant since = sent.minus(java.time.Duration.ofDays(30));
        List<Long> candidates = orders.findAll().stream()
                .filter(order -> !order.getId().equals(email.getOrderId()) && !matched.contains(order.getId()))
                .filter(order -> order.getReplacedByOrderId() == null)
                .filter(order -> facts.shopKey().equals(order.getShopKey()))
                .filter(order -> order.getOrderNumber() != null)
                .filter(order -> order.getFirstEmailAt() != null
                        && !order.getFirstEmailAt().isBefore(since)
                        && !order.getFirstEmailAt().isAfter(sent))
                .filter(order -> claims.findByOrderId(order.getId()).stream()
                        .noneMatch(claim -> claim.getClaim().startsWith("track:")))
                .filter(order -> {
                    Stage then = Stage.UNKNOWN;
                    for (ReceivedEmail earlier : emails.findByOrderIdOrderBySentAtAscIdAsc(order.getId())) {
                        if (earlier.getSentAt() != null && earlier.getSentAt().isBefore(sent)) {
                            then = advance(then, earlier.getStage());
                        }
                    }
                    return !then.finished();
                })
                .map(Order::getId)
                .toList();
        return candidates.size() == 1 ? candidates.get(0) : null;
    }

    /**
     * The order whose delivery this extra was bought at.
     *
     * <p>A delivery crew may sell small extras at the door. The shop's three emails about one (a
     * payment request, the receipt, a till invoice under a new order number) share nothing with the
     * order being delivered, so the delivery and its extra would show as two orders on the day it
     * came. An email saying it was bought during the delivery joins the shop's one order
     * that was out for delivery or delivered from a day before it to a few hours after; the other
     * two follow through the invoice number they share with it. Two such orders: it stays apart.
     * The shop's own "delivered" email may mention the extra too, which is harmless: it is already there.
     */
    private Long theDeliveryThisWasBoughtAt(ReceivedEmail email, EmailFacts facts, Set<Long> matched) {
        if (facts.fromCarrier() || facts.shopKey() == null || email.getSentAt() == null
                || !StageRules.boughtAtTheDoor(email.getBodyText())) {
            return null;
        }
        java.time.Instant from = email.getSentAt().minus(java.time.Duration.ofHours(24));
        java.time.Instant to = email.getSentAt().plus(java.time.Duration.ofHours(6));
        List<Long> candidates = orders.findAll().stream()
                .filter(order -> order.getReplacedByOrderId() == null)
                .filter(order -> facts.shopKey().equals(order.getShopKey()))
                // The extra's own paperwork (its till invoice reads as delivered) is not the delivery.
                .filter(order -> !matched.contains(order.getId()))
                .filter(order -> emails.findByOrderIdOrderBySentAtAscIdAsc(order.getId()).stream()
                        .anyMatch(other -> !other.getId().equals(email.getId())
                                && (other.getStage() == Stage.OUT_FOR_DELIVERY || other.getStage() == Stage.DELIVERED)
                                && other.getSentAt() != null
                                && !other.getSentAt().isBefore(from) && !other.getSentAt().isAfter(to)))
                .map(Order::getId)
                .toList();
        return candidates.size() == 1 ? candidates.get(0) : null;
    }

    /** A subject that says the email is an invoice. */
    private static final java.util.regex.Pattern AN_INVOICE =
            java.util.regex.Pattern.compile("\\b(?:invoice|factuur)\\b", java.util.regex.Pattern.CASE_INSENSITIVE);

    /**
     * The order an invoice is the paperwork for, when the invoice states only its own number.
     *
     * <p>A shop's "This is your invoice #…" may be a copy of the invoice the reader asked for. It
     * gives the invoice's number, which no other email carries, and says nothing about the order.
     * It would be a second order beside the real one: no items, no price, no delivery day,
     * and nothing that could ever finish it. So an invoice that brings no news and no parcel joins
     * the shop's order begun in the 30 days before it, whatever stage that order is in, because an
     * invoice comes as readily after the delivery as before. Exactly one, or it stays on its own:
     * an invoice is sometimes the only email a purchase ever sends, and with two recent orders
     * nothing says which it is for.
     *
     * <p>An invoice worded as "the invoice for your order …" is left out on purpose. It reads as an
     * order being placed and states the order's own number, so it either found its order already
     * or is a purchase of its own.
     */
    private Long theOrderThisInvoiceIsFor(ReceivedEmail email, EmailFacts facts, Set<String> wanted) {
        if (facts.stage() != Stage.UNKNOWN || facts.fromCarrier() || facts.shopKey() == null
                || email.getSentAt() == null || email.getSubject() == null
                || !AN_INVOICE.matcher(email.getSubject()).find()
                || wanted.stream().anyMatch(claim -> claim.startsWith("track:"))) {
            return null;
        }
        java.time.Instant sent = email.getSentAt();
        java.time.Instant since = sent.minus(java.time.Duration.ofDays(30));
        List<Long> candidates = orders.findAll().stream()
                .filter(order -> !order.getId().equals(email.getOrderId()))
                .filter(order -> order.getReplacedByOrderId() == null)
                .filter(order -> facts.shopKey().equals(order.getShopKey()))
                .filter(order -> order.getOrderNumber() != null)
                // An order some email has said something about. One made of nothing but an earlier
                // invoice is not it, or a monthly bill would chain every month onto the last.
                .filter(order -> order.getStage() != null && order.getStage() != Stage.UNKNOWN)
                .filter(order -> order.getFirstEmailAt() != null
                        && !order.getFirstEmailAt().isBefore(since)
                        && !order.getFirstEmailAt().isAfter(sent))
                .map(Order::getId)
                .toList();
        return candidates.size() == 1 ? candidates.get(0) : null;
    }

    /** "examplegadgets" out of "examplegadgets.example". */
    private static String labelOf(String shopKey) {
        if (shopKey == null) {
            return null;
        }
        int dot = shopKey.indexOf('.');
        return dot > 0 ? shopKey.substring(0, dot) : shopKey;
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

    private void mergeInto(Long from, Long into) {
        log.info("Merging order #{} into #{}: an email claimed both", from, into);
        // Everything else about an order can be worked out again from its emails, so it is left to
        // the rebuild. These two cannot: if the reader ticked the order that is about to disappear
        // off — or said it never turned up despite the shop's claim — that is a statement no email
        // will ever repeat, and losing it would put the order back where they had already dealt with
        // it. The earlier mark wins, being when the reader first said so.
        Order source = orders.findById(from).orElse(null);
        Order target = orders.findById(into).orElse(null);
        if (source != null && target != null) {
            if (earlier(source.getMarkedDeliveredAt(), target.getMarkedDeliveredAt())) {
                target.setMarkedDeliveredAt(source.getMarkedDeliveredAt());
            }
            if (earlier(source.getMarkedNotDeliveredAt(), target.getMarkedNotDeliveredAt())) {
                target.setMarkedNotDeliveredAt(source.getMarkedNotDeliveredAt());
            }
            if (earlier(source.getDismissedAt(), target.getDismissedAt())) {
                target.setDismissedAt(source.getDismissedAt());
            }
            // The carrier's tracking is not in any email either. Kept from whichever row looked
            // it up last; the next lookup replaces it anyway.
            if (later(source.getCarrierCheckedAt(), target.getCarrierCheckedAt())) {
                target.setCarrierTracking(source.getCarrierFrom(), source.getCarrierTo(), source.getCarrierWindow(),
                        source.getCarrierNote(), source.getCarrierDeliveredAt(), source.isCarrierAtPickupPoint(),
                        source.getCarrierCheckedAt());
                target.setCarrierSteps(source.getCarrierSteps());
            }
            // Same reasoning, third statement of the same kind: the reader said this order was made
            // good by another one, and no email will ever say it again.
            if (target.getReplacedByOrderId() == null) {
                target.setReplacedByOrderId(source.getReplacedByOrderId());
            }
            // ...but not at itself. A merge can bring both ends of a replacement link into one row —
            // the order that vanishes is the one this points at, or is the one pointing at this —
            // and an order cannot have been replaced by the order it now is.
            Long points = target.getReplacedByOrderId();
            if (into.equals(points) || from.equals(points)) {
                target.setReplacedByOrderId(null);
            }
            orders.save(target);
        }
        // Anything else pointing at the order about to disappear has to be told where it went, or it
        // is left naming a row that no longer exists.
        for (Order pointing : orders.findByReplacedByOrderId(from)) {
            if (pointing.getId().equals(from) || pointing.getId().equals(into)) {
                continue;   // both ends of the link have become one order; handled above
            }
            pointing.setReplacedByOrderId(into);
            orders.save(pointing);
        }
        claims.findByOrderId(from).forEach(claim -> claim.setOrderId(into));
        emails.findByOrderIdOrderBySentAtAscIdAsc(from).forEach(other -> other.setOrderId(into));
        orders.deleteById(from);
    }

    /** Whether the mark being kept is one the reader made, and made first. */
    private static boolean earlier(java.time.Instant candidate, java.time.Instant existing) {
        return candidate != null && (existing == null || candidate.isBefore(existing));
    }

    private static boolean later(java.time.Instant candidate, java.time.Instant existing) {
        return candidate != null && (existing == null || candidate.isAfter(existing));
    }

    /**
     * Rewrites an order from the emails that belong to it. Each field takes its value from the most
     * recent email that stated one, so a carrier's update can move the delivery date forward without
     * erasing the price the confirmation carried.
     */
    @Transactional
    public void rebuild(Long orderId) {
        Order order = orders.findById(orderId).orElse(null);
        if (order == null) {
            return;
        }
        List<ReceivedEmail> belonging = emails.findByOrderIdOrderBySentAtAscIdAsc(orderId);
        if (belonging.isEmpty()) {
            // Nothing left to have been replaced by this. Cleared rather than left behind, because a
            // link to a row that no longer exists would keep the order that holds it off the list of
            // outstanding orders for a reason nobody could see.
            for (Order pointing : orders.findByReplacedByOrderId(orderId)) {
                pointing.setReplacedByOrderId(null);
                orders.save(pointing);
            }
            claims.deleteByOrderId(orderId);
            orders.deleteById(orderId);
            return;
        }
        List<ReceivedEmail> newestFirst = new ArrayList<>(belonging);
        java.util.Collections.reverse(newestFirst);

        // The shop is whoever sold the thing. Carriers deliver for shops they never name, so their
        // emails are only consulted when nothing else is available.
        ReceivedEmail shopEmail = belonging.stream().filter(e -> !e.isFromCarrier()).findFirst().orElse(belonging.get(0));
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
        order.setOrderNumber(firstOrderNumber(belonging));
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

        Stage stage = stageFrom(belonging);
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

        order.setFirstEmailAt(belonging.get(0).getSentAt());
        order.setLastEmailAt(newestFirst.get(0).getSentAt());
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
        orders.save(order);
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
            process(email.getId());
        }
    }

    /**
     * How far along the order is, from its emails read in the order they arrived.
     *
     * <p>This used to be the furthest stage any email had claimed, which is wrong twice over: an
     * order delivered and then sent back stayed "Delivered" for ever, and one wrongly-read email
     * anywhere in a long correspondence outranked every correct one after it.
     *
     * <p>Reading them in arrival order fixes both, with one qualification. Mail about a parcel
     * genuinely arrives out of sequence — a carrier's "on its way" regularly overtakes the shop's
     * "we've packed it" — so an ordinary update only ever moves an order forwards. A final word is
     * different: cancelled, returned and delivered are all the shop closing the matter, so the
     * latest of those is taken as said, and nothing that was already in flight undoes it.
     */
    private static Stage stageFrom(List<ReceivedEmail> oldestFirst) {
        Stage current = Stage.UNKNOWN;
        for (ReceivedEmail email : oldestFirst) {
            current = advance(current, email.getStage());
        }
        return current;
    }

    /**
     * Where an order stands after one more email, given where it stood before. The single step of
     * {@link #stageFrom}, public so the order page can say what each email changed by the very same
     * rule that decided the order's state.
     */
    public static Stage advance(Stage current, Stage said) {
        if (said == null || said == Stage.UNKNOWN) {
            return current;
        }
        if (said.finished()) {
            return said;
        }
        // "Waiting at the pickup point" after "delivered" is the carrier correcting itself: PostNL
        // and the shop both call a parcel dropped at a PostNL point delivered, and only the later
        // mail says it still has to be collected. Collection itself comes as a new "delivered".
        if (current == Stage.DELIVERED && said == Stage.READY_FOR_PICKUP) {
            return said;
        }
        return !current.finished() && said.rank() > current.rank() ? said : current;
    }

    /**
     * The shop's own reference, preferring the earliest email that stated one: the confirmation is
     * the message a person would recognise the number from, and later mail sometimes quotes a
     * different internal reference alongside it.
     */
    private String firstOrderNumber(List<ReceivedEmail> belonging) {
        for (ReceivedEmail email : belonging) {
            if (!email.isFromCarrier() && email.getOrderNumbers() != null && !email.getOrderNumbers().isBlank()) {
                return email.getOrderNumbers().split(" ")[0];
            }
        }
        return null;
    }

    private String latest(List<ReceivedEmail> newestFirst, java.util.function.Function<ReceivedEmail, String> field) {
        return newestFirst.stream().map(field).filter(v -> v != null && !v.isBlank()).findFirst().orElse(null);
    }

    private LocalDate dayOf(java.time.Instant instant) {
        return (instant == null ? java.time.Instant.now() : instant).atZone(HomeZone.get()).toLocalDate();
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

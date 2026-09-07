package work.osmosis.ordersapp.order;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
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
import work.osmosis.ordersapp.extract.Stage;
import work.osmosis.ordersapp.extract.TrackingNumber;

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
    private static final ZoneId AMSTERDAM = ZoneId.of("Europe/Amsterdam");

    private final ReceivedEmailRepository emails;
    private final OrderRepository orders;
    private final OrderClaimRepository claims;
    private final EmailCodeRepository codes;
    private final EmailExtractor extractor;

    public OrderAssembler(
            ReceivedEmailRepository emails,
            OrderRepository orders,
            OrderClaimRepository claims,
            EmailCodeRepository codes,
            EmailExtractor extractor) {
        this.emails = emails;
        this.orders = orders;
        this.claims = claims;
        this.codes = codes;
        this.extractor = extractor;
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
                email.getSubject(), email.getSenderAddress(), email.getBodyText(), email.getSentAt());

        email.setExtracted(
                facts.shopKey(),
                facts.shopName(),
                facts.fromCarrier(),
                joinOrderNumbers(facts.orderNumbers()),
                joinTracking(facts.tracking()),
                facts.total(),
                facts.itemSummary(),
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
        // A carrier's order number, on the rare occasion it quotes one, belongs to the shop, not to
        // the carrier — and the carrier does not say which shop. Claiming it under the carrier's own
        // name would build an identity no shop email can ever match, so it is left alone.
        if (!facts.fromCarrier()) {
            for (String number : facts.orderNumbers()) {
                result.add("order:" + facts.shopKey() + ":" + number);
            }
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
     * The other half of the same question, for when the messages arrive the other way round.
     *
     * <p>{@link #alsoAnswersTo} only works if the email stating the number plainly was filed first.
     * When the shipping notice comes first it is filed knowing nothing, so the confirmation that
     * follows has to go looking: it asks whether any earlier email of this shop quietly mentioned
     * the number it states, and adopts that email's order if one did.
     *
     * <p>Only labelled numbers are ever used to search. A code is never matched against another
     * code, which is what keeps a constant printed in every one of a shop's emails from joining
     * them all together — that mistake welded 38 separate takeaway orders into one.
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
        // the rebuild. This one thing cannot: if the reader ticked off the order that is about to
        // disappear, that is a statement no email will ever repeat, and losing it would make the
        // order reappear as outstanding. The earlier of the two marks wins, being when the reader
        // first said the thing had arrived.
        Order source = orders.findById(from).orElse(null);
        Order target = orders.findById(into).orElse(null);
        if (source != null && target != null && source.getMarkedDeliveredAt() != null
                && (target.getMarkedDeliveredAt() == null
                    || source.getMarkedDeliveredAt().isBefore(target.getMarkedDeliveredAt()))) {
            target.setMarkedDeliveredAt(source.getMarkedDeliveredAt());
            orders.save(target);
        }
        claims.findByOrderId(from).forEach(claim -> claim.setOrderId(into));
        emails.findByOrderIdOrderBySentAtAscIdAsc(from).forEach(other -> other.setOrderId(into));
        orders.deleteById(from);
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

        ReceivedEmail withDate = newestFirst.stream().filter(e -> e.getExpectedFrom() != null).findFirst().orElse(null);
        order.setExpectedFrom(withDate == null ? null : withDate.getExpectedFrom());
        order.setExpectedTo(withDate == null ? null : withDate.getExpectedTo());
        order.setDeliveryDateAssumed(withDate == null);

        order.setStage(belonging.stream()
                .map(ReceivedEmail::getStage)
                .filter(Objects::nonNull)
                .max(Comparator.comparingInt(Stage::rank))
                .orElse(Stage.UNKNOWN));

        order.setFirstEmailAt(belonging.get(0).getSentAt());
        order.setLastEmailAt(newestFirst.get(0).getSentAt());
        order.setEmailCount(belonging.size());
        order.setSortDate(order.getExpectedFrom() != null ? order.getExpectedFrom() : dayOf(order.getLastEmailAt()));
        orders.save(order);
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
        return (instant == null ? java.time.Instant.now() : instant).atZone(AMSTERDAM).toLocalDate();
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

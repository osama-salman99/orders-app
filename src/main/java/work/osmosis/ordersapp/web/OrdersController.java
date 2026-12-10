package work.osmosis.ordersapp.web;

import eu.osmosis.auth.core.RequiresPrivilege;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import work.osmosis.ordersapp.domain.Order;
import work.osmosis.ordersapp.domain.OrderRepository;
import work.osmosis.ordersapp.domain.ReceivedEmail;
import work.osmosis.ordersapp.domain.ReceivedEmailRepository;
import work.osmosis.ordersapp.extract.ReplacementRules;
import work.osmosis.ordersapp.extract.Stage;
import work.osmosis.ordersapp.extract.TrackingNumber;
import work.osmosis.ordersapp.order.DhlParcel;
import work.osmosis.ordersapp.order.OrderAssembler;
import work.osmosis.ordersapp.order.ProductImages;
import work.osmosis.ordersapp.order.ReaderMarks;
import work.osmosis.ordersapp.order.ReaderQuestions;

/**
 * What the two pages read.
 *
 * <p>The timeline comes back in exactly one order — earliest expected delivery first — because the
 * page has no other way of showing it. Sorting is not an option offered to the reader, so it is not
 * an option offered here either.
 */
@RestController
@RequiresPrivilege(OrdersController.VIEW)
public class OrdersController {

    /** Reading orders, their emails and pictures. */
    static final String VIEW = "orders:view";
    /** Marking an order delivered, not delivered, dismissed or replaced, and undoing those. */
    static final String EDIT = "orders:edit";

    private final OrderRepository orders;
    private final ReceivedEmailRepository emails;
    private final String deliveryPostcode;
    private final ReaderMarks marks;
    private final ProductImages images;
    private final ReaderQuestions questions;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final java.time.ZoneId AMSTERDAM = java.time.ZoneId.of("Europe/Amsterdam");

    public OrdersController(
            OrderRepository orders,
            ReceivedEmailRepository emails,
            @Value("${orders.delivery-postcode:}") String deliveryPostcode,
            ReaderMarks marks,
            ProductImages images,
            ReaderQuestions questions) {
        this.questions = questions;
        this.orders = orders;
        this.emails = emails;
        this.deliveryPostcode = deliveryPostcode;
        this.marks = marks;
        this.images = images;
    }

    /**
     * One row of the timeline.
     *
     * @param finished whether this is over and belongs in the folded-away history
     * @param markedDelivered whether the reader said it had arrived
     * @param markedNotDelivered whether the reader said it had not, against a shop that said it had
     * @param stageFinished whether a shop said it arrived, which is a claim and not always a fact
     * @param quiet whether nothing has been heard about it in a long time, which is worth saying
     *     but is not the same as knowing it arrived
     * @param image where to ask this service for the shop's picture of what was bought, or null when
     *     no email about this order showed one. Deliberately this service's own address rather than
     *     the retailer's: see {@code ProductImages} for why the page never links to a shop directly
     * @param replacedBy the order sent out to make up for this one, when the reader has said there
     *     was one. Its presence is what closes this order
     * @param replaces the orders this one was sent out to make up for, usually none and occasionally
     *     more than one
     * @param dismissed whether the reader said this is not a real order
     */
    public record OrderRow(
            Long id,
            String shop,
            String title,
            String orderNumber,
            String total,
            LocalDate expectedFrom,
            LocalDate expectedTo,
            LocalDate sortDate,
            Instant updatedAt,
            boolean dateAssumed,
            String stage,
            String stageLabel,
            boolean finished,
            boolean markedDelivered,
            boolean markedNotDelivered,
            boolean stageFinished,
            boolean quiet,
            int emailCount,
            String image,
            List<Parcel> parcels,
            Link replacedBy,
            List<Link> replaces,
            boolean dismissed,
            String carrierWindow,
            String carrierNote,
            Instant carrierCheckedAt,
            boolean question) {}

    /** What "not an order" answers with: the handle that takes the answer back. */
    public record SetAside(String undo) {}

    /**
     * Another order, named the way a person would recognise it.
     *
     * <p>Enough to show and to follow, and nothing else: the page has the whole list in hand and can
     * look the rest up itself, and an order carrying full copies of its neighbours would grow a
     * second copy of every field that ever has to be kept in step.
     */
    public record Link(Long id, String shop, String name) {}

    /**
     * An order that might be the replacement for another, offered for the reader to pick from.
     *
     * @param suggested whether there is a reason to think this is the one — the shop's own words
     *     saying it is sending something out again, or a total matching to the cent
     * @param why that reason in the words the page shows, or null when it is only a possibility
     */
    public record Candidate(
            Long id,
            String shop,
            String title,
            String orderNumber,
            String total,
            LocalDate sortDate,
            boolean suggested,
            String why) {}

    /** A parcel number with the page that will show where it is, when the carrier is known. */
    public record Parcel(String carrier, String number, String url) {}

    /**
     * One of the emails an order was assembled from, with what it changed about the order: the state
     * it moved the order to, the delivery date it set, and the parcel numbers it first mentioned.
     * Each is null or empty when the email left that part as it was.
     *
     * <p>The carrier's own steps come as rows of this kind too ({@code fromCarrier}), placed among
     * the emails by when they happened: the subject is what happened, the sender is the carrier, and
     * only the step that delivered the order has a state, so its dot shows it.
     */
    public record EmailRow(
            Long id,
            String subject,
            String sender,
            String sentAt,
            String stage,
            String stageLabel,
            String became,
            String becameLabel,
            String expectedFrom,
            String expectedTo,
            List<String> newParcels,
            boolean fromCarrier) {}

    public record OrderDetail(OrderRow order, List<EmailRow> emails) {}

    @GetMapping("/api/orders")
    public List<OrderRow> list() {
        // Both ends of every replacement link, worked out once for the whole list rather than looked
        // up again for each of a few hundred rows that almost never have one.
        List<Order> timeline = orders.timeline();
        Map<Long, Order> byId = new LinkedHashMap<>();
        timeline.forEach(order -> byId.put(order.getId(), order));
        Map<Long, List<Order>> replacing = new LinkedHashMap<>();
        for (Order order : timeline) {
            if (order.getReplacedByOrderId() != null) {
                replacing.computeIfAbsent(order.getReplacedByOrderId(), key -> new ArrayList<>()).add(order);
            }
        }
        // Every order's parcel numbers in one query too: asking per order loaded each of its emails,
        // bodies and all, a few hundred times over for every look at the list.
        Map<Long, List<String>> tracking = new LinkedHashMap<>();
        for (Object[] pair : emails.trackingNumbersByOrder()) {
            tracking.computeIfAbsent((Long) pair[0], key -> new ArrayList<>()).add((String) pair[1]);
        }
        List<OrderRow> rows = new ArrayList<>();
        for (Order order : timeline) {
            rows.add(rowOf(
                    order,
                    order.getReplacedByOrderId() == null ? null : byId.get(order.getReplacedByOrderId()),
                    replacing.getOrDefault(order.getId(), List.of()),
                    tracking.getOrDefault(order.getId(), List.of())));
        }
        // The page draws the rows in the order given: by when each order last moved, latest last.
        rows.sort(Comparator.comparing(OrderRow::updatedAt, Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(OrderRow::id));
        return rows;
    }

    @GetMapping("/api/orders/{id}")
    public ResponseEntity<OrderDetail> detail(@PathVariable Long id) {
        Optional<Order> found = orders.findById(id);
        if (found.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        List<EmailRow> story = new ArrayList<>();
        // Replayed alongside the story, email by email, so each row can say what it changed.
        Stage standing = Stage.UNKNOWN;
        LocalDate knownFrom = null;
        LocalDate knownTo = null;
        Set<String> knownParcels = new HashSet<>();
        for (ReceivedEmail email : emails.findByOrderIdOrderBySentAtAscIdAsc(id)) {
            Stage stage = email.getStage() == null ? Stage.UNKNOWN : email.getStage();
            Stage after = OrderAssembler.advance(standing, stage);
            Stage became = after == standing ? null : after;
            standing = after;
            LocalDate setFrom = null;
            LocalDate setTo = null;
            if (email.getExpectedFrom() != null
                    && !(email.getExpectedFrom().equals(knownFrom) && Objects.equals(email.getExpectedTo(), knownTo))) {
                setFrom = email.getExpectedFrom();
                setTo = email.getExpectedTo();
                knownFrom = setFrom;
                knownTo = setTo;
            }
            List<String> newParcels = new ArrayList<>();
            for (TrackingNumber tracking : OrderAssembler.parseTracking(email.getTrackingNumbers())) {
                if (knownParcels.add(tracking.number())) {
                    newParcels.add(tracking.number());
                }
            }
            story.add(new EmailRow(
                    email.getId(),
                    email.getSubject(),
                    email.getSenderName() == null || email.getSenderName().isBlank()
                            ? email.getSenderAddress()
                            : email.getSenderName(),
                    email.getSentAt() == null ? null : email.getSentAt().toString(),
                    stage.name(),
                    stage.label(),
                    became == null ? null : became.name(),
                    became == null ? null : became.label(),
                    setFrom == null ? null : setFrom.toString(),
                    setTo == null ? null : setTo.toString(),
                    newParcels,
                    false));
        }
        OrderRow row = rowOf(found.get());
        Set<String> carriers = new HashSet<>();
        row.parcels().forEach(parcel -> carriers.add(parcel.carrier()));
        story.addAll(carrierStepsOf(found.get(), carriers));
        // Stable, so emails without a time keep their place; Instants order by time as strings do not.
        story.sort(Comparator.comparing(
                (EmailRow r) -> r.sentAt() == null ? Instant.MIN : Instant.parse(r.sentAt())));
        return ResponseEntity.ok(new OrderDetail(row, story));
    }

    /** The carrier's steps from its last lookup, as rows of the order's story; see {@link EmailRow}. */
    private List<EmailRow> carrierStepsOf(Order order, Set<String> carriers) {
        String stored = order.getCarrierSteps();
        if (stored == null || stored.isBlank()) {
            return List.of();
        }
        String carrier = carriers.size() == 1 ? carriers.iterator().next() : "The carrier";
        Instant delivered = order.getCarrierDeliveredAt();
        List<EmailRow> rows = new ArrayList<>();
        try {
            for (JsonNode step : JSON.readTree(stored)) {
                Instant at = Instant.parse(step.path("at").asText());
                boolean delivers = at.equals(delivered);
                rows.add(new EmailRow(null, step.path("what").asText(), carrier, at.toString(), null, null,
                        delivers ? Stage.DELIVERED.name() : null, delivers ? Stage.DELIVERED.label() : null,
                        null, null, List.of(), true));
            }
        } catch (RuntimeException e) {
            return List.of();   // a row the page cannot read is no reason to lose the emails
        }
        return rows;
    }

    /**
     * How long without a word before an order is worth remarking on.
     *
     * <p>Shops stop writing once the thing has arrived, and plenty of them never send the email that
     * would say so. This once counted as delivery, which kept the page short but meant the app was
     * quietly deciding that orders it knew nothing about had arrived. That decision is the reader's:
     * an order stays out in the open until a shop confirms delivery or the reader ticks it off. So
     * silence is now only ever said out loud — "went quiet" is a prompt to look, not a conclusion.
     */
    private static final Duration LONG_SILENCE = Duration.ofDays(30);

    /** One row, for the pages that are looking at a single order and can afford to ask. */
    private OrderRow rowOf(Order order) {
        Order replacement = order.getReplacedByOrderId() == null
                ? null
                : orders.findById(order.getReplacedByOrderId()).orElse(null);
        List<String> tracking = emails.findByOrderIdOrderBySentAtAscIdAsc(order.getId()).stream()
                .map(ReceivedEmail::getTrackingNumbers)
                .filter(Objects::nonNull)
                .toList();
        return rowOf(order, replacement, orders.findByReplacedByOrderId(order.getId()), tracking);
    }

    private OrderRow rowOf(Order order, Order replacement, List<Order> replaces, List<String> tracking) {
        Stage stage = order.getStage() == null ? Stage.UNKNOWN : order.getStage();
        boolean quiet = !stage.finished() && !order.isSettled() && hasGoneQuiet(order);
        return new OrderRow(
                order.getId(),
                order.getShopName(),
                order.getTitle(),
                order.getOrderNumber(),
                order.getTotal(),
                order.getExpectedFrom(),
                order.getExpectedTo(),
                dayOf(order),
                lastUpdateOf(order),
                order.isDeliveryDateAssumed(),
                // A hand-marked order reads as delivered, because that is what the reader said. Long
                // silence gets its own neutral state instead of the last thing a shop happened to
                // say, because "On its way" is a poor description of an order nobody has mentioned
                // since 2022.
                stateOf(order, stage, quiet),
                labelOf(order, stage, quiet),
                order.isSettled(),
                order.getMarkedDeliveredAt() != null,
                order.readerSaysNotHere(),
                stage.finished(),
                quiet,
                order.getEmailCount(),
                // Only a picture already on disk is offered. Promising one the shop refused (IKEA
                // refuses this machine every time) made the page ask for it on every load and log
                // a failed request each time; ImageWarmer fetches new ones in the background, so a
                // fresh picture shows up within minutes all the same.
                images.cached(order.getImageUrl()).isPresent()
                        ? "/api/orders/" + order.getId() + "/image"
                        : null,
                parcelsOf(tracking),
                linkTo(replacement),
                replaces.stream().map(OrdersController::linkTo).toList(),
                order.getDismissedAt() != null,
                order.getCarrierWindow(),
                DhlParcel.noteFor(order.getCarrierNote(), stage),
                order.getCarrierCheckedAt(),
                // Asked only while the order is still open in every other way: one the reader has
                // already marked or set aside has had its answer.
                order.isInQuestion() && !order.isSettled());
    }

    /** How another order is named on this one: the shop's reference if it has one, else the goods. */
    private static Link linkTo(Order other) {
        if (other == null) {
            return null;
        }
        String name = other.getOrderNumber();
        if (name == null || name.isBlank()) {
            name = other.getTitle();
        }
        if (name == null || name.isBlank()) {
            name = "order #" + other.getId();
        }
        return new Link(other.getId(), other.getShopName(), name);
    }

    private static String stateOf(Order order, Stage stage, boolean quiet) {
        if (order.getDismissedAt() != null) {
            return "DISMISSED";
        }
        // Checked before everything else, because it exists precisely to contradict what follows.
        if (order.readerSaysNotHere()) {
            // ...except by the thing that closes the question for good. An order that never turned up
            // and was sent out again has been dealt with, and going on calling it missing would keep
            // asking the reader to do something they have already done.
            return order.getReplacedByOrderId() != null ? "REPLACED" : "NOT_HERE";
        }
        if (order.getReplacedByOrderId() != null) {
            return "REPLACED";
        }
        if (order.getMarkedDeliveredAt() != null && !stage.finished()) {
            return "DELIVERED";
        }
        return quiet ? "QUIET" : stage.name();
    }

    private static String labelOf(Order order, Stage stage, boolean quiet) {
        if (order.getDismissedAt() != null) {
            return "Not a real order";
        }
        // Short enough for the badge on a row, and it says the part that is news: this order is over
        // because another one took its place. Which order that was is written out underneath, where
        // there is room for it and for the link.
        if (order.getReplacedByOrderId() != null) {
            return "Re-ordered";
        }
        // Says who claimed what, rather than picking a winner: the shop's mail said it arrived, and
        // the reader says it did not. Both of those are worth seeing at a glance, and "Missing" on
        // its own would hide the half of it that explains why the order looks settled elsewhere.
        if (order.readerSaysNotHere()) {
            return stage.finished() ? "Never arrived despite tracking" : "Never arrived";
        }
        if (order.getMarkedDeliveredAt() != null && !stage.finished()) {
            return "Delivered";
        }
        return quiet ? "Went quiet" : stage.label();
    }

    /**
     * When an order last moved: its newest email, the carrier's newest step, or the reader saying it
     * arrived or never came. The list is ranked by this, so what just happened is at the bottom by
     * today, whatever day the parcel was expected ( it was ranked by
     * expected delivery, which kept orders no shop gave a day for apart at the far ends of the list,
     * and an IKEA pickup ticked off today jumped out of sight). A tick given long after the last
     * email, as when old orders were tidied up in one go, says nothing about the order and is left
     * out, so those keep their place.
     */
    static Instant lastUpdateOf(Order order) {
        Instant last = order.getLastEmailAt();
        last = later(last, order.getCarrierDeliveredAt());
        last = later(last, newestStepOf(order.getCarrierSteps()));
        for (Instant mark : new Instant[] {order.getMarkedDeliveredAt(), order.getMarkedNotDeliveredAt()}) {
            if (mark != null && (order.getLastEmailAt() == null
                    || !mark.isAfter(order.getLastEmailAt().plus(LONG_SILENCE)))) {
                last = later(last, mark);
            }
        }
        return last;
    }

    /** The day the list shows an order under: the day it last moved, in the reader's time zone. */
    private static LocalDate dayOf(Order order) {
        Instant last = lastUpdateOf(order);
        return last == null ? order.getSortDate() : last.atZone(AMSTERDAM).toLocalDate();
    }

    private static Instant later(Instant a, Instant b) {
        return a == null || (b != null && b.isAfter(a)) ? b : a;
    }

    private static Instant newestStepOf(String stored) {
        if (stored == null || stored.isBlank()) {
            return null;
        }
        Instant newest = null;
        try {
            for (JsonNode step : JSON.readTree(stored)) {
                newest = later(newest, Instant.parse(step.path("at").asText()));
            }
        } catch (RuntimeException e) {
            return newest;   // a step that cannot be read moves nothing
        }
        return newest;
    }

    private boolean hasGoneQuiet(Order order) {
        return order.getLastEmailAt() != null
                && order.getLastEmailAt().isBefore(Instant.now().minus(LONG_SILENCE));
    }

    /**
     * The reader's own word that an order arrived, for the many that never got a delivery email.
     *
     * <p>Kept separately from everything the emails say, because rebuilding an order from its emails
     * happens whenever the rules improve and must never undo this.
     */
    @RequiresPrivilege(EDIT)
    @PostMapping("/api/orders/{id}/delivered")
    public ResponseEntity<OrderRow> markDelivered(@PathVariable Long id) {
        return setMark(id, Instant.now());
    }

    /** Undo — for a row ticked off by mistake. */
    @RequiresPrivilege(EDIT)
    @DeleteMapping("/api/orders/{id}/delivered")
    public ResponseEntity<OrderRow> unmarkDelivered(@PathVariable Long id) {
        return setMark(id, null);
    }

    /**
     * The reader's word that an order never turned up, whatever the shop's mail said.
     *
     * <p>The other direction of the same control, and the one that matters more: a shop saying a
     * parcel was delivered is a claim about the world that is sometimes simply untrue, and this is
     * the only way to say so. It is written down rather than acted on — nothing about the emails is
     * altered, and the order goes back among the outstanding ones where it can be chased.
     */
    @RequiresPrivilege(EDIT)
    @PostMapping("/api/orders/{id}/not-delivered")
    public ResponseEntity<OrderRow> markNotDelivered(@PathVariable Long id) {
        return setNotHere(id, Instant.now());
    }

    /** Undo, for either kind of mark: back to whatever the emails say. */
    @RequiresPrivilege(EDIT)
    @DeleteMapping("/api/orders/{id}/not-delivered")
    public ResponseEntity<OrderRow> unmarkNotDelivered(@PathVariable Long id) {
        return setNotHere(id, null);
    }

    /**
     * The reader's word that this is not a real order at all, so it leaves the list and the numbers.
     * Nothing about its emails changes, and it is undone the same way as the other marks.
     */
    @RequiresPrivilege(EDIT)
    @PostMapping("/api/orders/{id}/dismissed")
    public ResponseEntity<OrderRow> dismiss(@PathVariable Long id) {
        return update(id, order -> order.setDismissedAt(Instant.now()));
    }

    @RequiresPrivilege(EDIT)
    @DeleteMapping("/api/orders/{id}/dismissed")
    public ResponseEntity<OrderRow> undismiss(@PathVariable Long id) {
        return update(id, order -> order.setDismissedAt(null));
    }

    private ResponseEntity<OrderRow> setMark(Long id, Instant when) {
        return update(id, order -> {
            order.setMarkedDeliveredAt(when);
            // The two marks contradict each other, so one replaces the other rather than sitting
            // beside it: saying an order arrived is also withdrawing any claim that it had not.
            order.setMarkedNotDeliveredAt(null);
        });
    }

    private ResponseEntity<OrderRow> setNotHere(Long id, Instant when) {
        return update(id, order -> {
            order.setMarkedNotDeliveredAt(when);
            order.setMarkedDeliveredAt(null);
        });
    }

    /**
     * Says that this order never came and that another one was sent out in its place.
     *
     * <p>A link rather than a merge, and that is the whole design. The two are genuinely two orders
     * — two numbers, two confirmations, two delivery dates — and folding them together would be
     * undone the next time the rules improve and every order is rebuilt from its emails. What is
     * true is only this: the first one is finished with, and the second one is why.
     */
    @RequiresPrivilege(EDIT)
    @PostMapping("/api/orders/{id}/replaced-by/{otherId}")
    public ResponseEntity<OrderRow> markReplaced(@PathVariable Long id, @PathVariable Long otherId) {
        if (id.equals(otherId) || orders.findById(otherId).isEmpty() || leadsBackTo(otherId, id)) {
            // An order cannot stand in for itself, nor for something already standing in for it.
            // Chains are fine — a replacement that also went missing is replaced in its turn — but a
            // ring would leave every order in it waiting on the next one for ever.
            return ResponseEntity.badRequest().build();
        }
        return update(id, order -> order.setReplacedByOrderId(otherId));
    }

    /** Undo — for a link made to the wrong order, or one the shop turned out to have delivered. */
    @RequiresPrivilege(EDIT)
    @DeleteMapping("/api/orders/{id}/replaced-by")
    public ResponseEntity<OrderRow> unmarkReplaced(@PathVariable Long id) {
        return update(id, order -> order.setReplacedByOrderId(null));
    }

    /** Whether following the replacements out of {@code from} ever arrives back at {@code target}. */
    private boolean leadsBackTo(Long from, Long target) {
        Long at = from;
        for (int steps = 0; at != null && steps < 50; steps++) {
            if (at.equals(target)) {
                return true;
            }
            at = orders.findById(at).map(Order::getReplacedByOrderId).orElse(null);
        }
        return false;
    }

    /**
     * The orders that could be the replacement for this one, likeliest first.
     *
     * <p>Nothing in the mail joins a replacement to what it replaces — the shop's own confirmation
     * of one names only the new number — so this does not try to decide. It narrows: the same shop,
     * after this order, not already spoken for. Then it says which of those have a reason behind
     * them, so that the obvious answer is at the top and the reader is still the one choosing.
     */
    @GetMapping("/api/orders/{id}/replacements")
    public ResponseEntity<List<Candidate>> replacementCandidates(@PathVariable Long id) {
        Optional<Order> found = orders.findById(id);
        if (found.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        Order lost = found.get();
        List<Candidate> candidates = new ArrayList<>();
        for (Order other : orders.timeline()) {
            if (other.getId().equals(id)
                    || other.getReplacedByOrderId() != null
                    || !sameShop(lost, other)
                    || !isAfter(other, lost)
                    || leadsBackTo(other.getId(), id)) {
                continue;
            }
            String why = reasonToSuggest(lost, other);
            candidates.add(new Candidate(
                    other.getId(),
                    other.getShopName(),
                    other.getTitle(),
                    other.getOrderNumber(),
                    other.getTotal(),
                    other.getSortDate(),
                    why != null,
                    why));
        }
        // Suggested ones first, then the most recent, because a replacement is arranged in a phone
        // call that has just happened.
        candidates.sort(Comparator.comparing(Candidate::suggested).reversed()
                .thenComparing(Candidate::id, Comparator.reverseOrder()));
        return ResponseEntity.ok(candidates.size() > MOST_CANDIDATES
                ? candidates.subList(0, MOST_CANDIDATES)
                : candidates);
    }

    /** How many are worth offering. Past this it is a list to search rather than a list to pick from. */
    private static final int MOST_CANDIDATES = 12;

    private static boolean sameShop(Order lost, Order other) {
        return lost.getShopKey() != null && lost.getShopKey().equals(other.getShopKey());
    }

    /** A replacement is arranged after the thing it replaces failed to turn up, never before. */
    private static boolean isAfter(Order other, Order lost) {
        return other.getFirstEmailAt() != null
                && lost.getFirstEmailAt() != null
                && other.getFirstEmailAt().isAfter(lost.getFirstEmailAt());
    }

    /**
     * Why this order looks like the replacement, in the words the page shows — or null when it is
     * merely possible, which most of them are.
     */
    private String reasonToSuggest(Order lost, Order other) {
        for (ReceivedEmail email : emails.findByOrderIdOrderBySentAtAscIdAsc(other.getId())) {
            if (ReplacementRules.says(email.getSubject(), email.getBodyText())) {
                return "the shop says this one is a replacement";
            }
        }
        if (lost.getTotal() != null && lost.getTotal().equals(other.getTotal())) {
            return "same total";
        }
        return null;
    }

    /**
     * The reader's yes to "is this an order?", asked about an order made only of mail found outside
     * the Orders label. It vouches for the sender, so this order and that sender's later mail are
     * ordinary orders from here on.
     */
    @RequiresPrivilege(EDIT)
    @PostMapping("/api/orders/{id}/is-order")
    public ResponseEntity<OrderRow> isAnOrder(@PathVariable Long id) {
        if (!orders.existsById(id)) {
            return ResponseEntity.notFound().build();
        }
        questions.yes(id);
        return orders.findById(id).map(order -> ResponseEntity.ok(rowOf(order)))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @RequiresPrivilege(EDIT)
    @DeleteMapping("/api/orders/{id}/is-order")
    public ResponseEntity<OrderRow> notSureAfterAll(@PathVariable Long id) {
        if (!orders.existsById(id)) {
            return ResponseEntity.notFound().build();
        }
        questions.notSureAfterAll(id);
        return orders.findById(id).map(order -> ResponseEntity.ok(rowOf(order)))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /**
     * The reader's no: mail from this sender is not about orders. The order goes, with every other
     * one waiting on the same sender, and the answer comes back with what undoes it.
     */
    @RequiresPrivilege(EDIT)
    @PostMapping("/api/orders/{id}/not-order")
    public ResponseEntity<SetAside> notAnOrder(@PathVariable Long id) {
        Optional<Order> found = orders.findById(id);
        if (found.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        // Only for an order the page is asking about: any other is set aside with "Not a real order".
        if (!found.get().isInQuestion()) {
            return ResponseEntity.status(409).build();
        }
        return ResponseEntity.ok(new SetAside(questions.no(id)));
    }

    @RequiresPrivilege(EDIT)
    @DeleteMapping("/api/not-order/{undo}")
    public ResponseEntity<SetAside> anOrderAfterAll(@PathVariable String undo) {
        questions.anOrderAfterAll(undo);
        return ResponseEntity.ok(new SetAside(null));
    }

    private ResponseEntity<OrderRow> update(Long id, java.util.function.Consumer<Order> change) {
        Optional<Order> found = orders.findById(id);
        if (found.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        Order order = found.get();
        change.accept(order);
        orders.save(order);
        // Also kept outside the database: these are the one thing the archive cannot rebuild.
        marks.save();
        return ResponseEntity.ok(rowOf(order));
    }

    /**
     * The token the pages need before they may change anything.
     *
     * <p>These are static files rather than rendered templates, so there is nowhere to stamp the
     * token into the HTML; the page asks for it instead. It is behind the same login as everything
     * else, so this hands it only to someone who is already signed in — which is the whole point of
     * the check.
     */
    // Part of the page, not a read of orders: someone who may only look still loads it, then gets a 403 on a change.
    @RequiresPrivilege("orders:*")
    @GetMapping("/api/csrf")
    public Map<String, String> csrf(CsrfToken token) {
        return Map.of("headerName", token.getHeaderName(), "token", token.getToken());
    }

    /**
     * The parcel numbers of the whole order, gathered from all of its emails.
     *
     * <p>The same number usually appears in several of them, and often the shop mentions it without
     * naming a carrier while the carrier's own email does. So the first mention that names a carrier
     * wins, and a bare number is only kept when nothing better turns up.
     */
    private List<Parcel> parcelsOf(List<String> trackingOfEachEmail) {
        Map<String, String> carrierByNumber = new LinkedHashMap<>();
        for (String stored : trackingOfEachEmail) {
            for (TrackingNumber tracking : OrderAssembler.parseTracking(stored)) {
                String known = carrierByNumber.get(tracking.number());
                if (known == null || known.isBlank()) {
                    carrierByNumber.put(tracking.number(), tracking.carrier());
                }
            }
        }
        List<Parcel> parcels = new ArrayList<>();
        carrierByNumber.forEach((number, carrier) ->
                parcels.add(new Parcel(
                        carrier, number, new TrackingNumber(carrier, number).trackingUrl(deliveryPostcode))));
        return parcels;
    }
}

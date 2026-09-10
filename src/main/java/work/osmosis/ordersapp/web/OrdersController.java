package work.osmosis.ordersapp.web;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
import work.osmosis.ordersapp.extract.Stage;
import work.osmosis.ordersapp.extract.TrackingNumber;
import work.osmosis.ordersapp.order.OrderAssembler;

/**
 * What the two pages read.
 *
 * <p>The timeline comes back in exactly one order — earliest expected delivery first — because the
 * page has no other way of showing it. Sorting is not an option offered to the reader, so it is not
 * an option offered here either.
 */
@RestController
public class OrdersController {

    private final OrderRepository orders;
    private final ReceivedEmailRepository emails;
    private final String deliveryPostcode;

    public OrdersController(
            OrderRepository orders,
            ReceivedEmailRepository emails,
            @Value("${orders.delivery-postcode:}") String deliveryPostcode) {
        this.orders = orders;
        this.emails = emails;
        this.deliveryPostcode = deliveryPostcode;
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
            List<Parcel> parcels) {}

    /** A parcel number with the page that will show where it is, when the carrier is known. */
    public record Parcel(String carrier, String number, String url) {}

    /** One of the emails an order was assembled from. */
    public record EmailRow(
            Long id, String subject, String sender, String sentAt, String stage, String stageLabel) {}

    public record OrderDetail(OrderRow order, List<EmailRow> emails) {}

    @GetMapping("/api/orders")
    public List<OrderRow> list() {
        List<OrderRow> rows = new ArrayList<>();
        for (Order order : orders.timeline()) {
            rows.add(rowOf(order));
        }
        return rows;
    }

    @GetMapping("/api/orders/{id}")
    public ResponseEntity<OrderDetail> detail(@PathVariable Long id) {
        Optional<Order> found = orders.findById(id);
        if (found.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        List<EmailRow> story = new ArrayList<>();
        for (ReceivedEmail email : emails.findByOrderIdOrderBySentAtAscIdAsc(id)) {
            Stage stage = email.getStage() == null ? Stage.UNKNOWN : email.getStage();
            story.add(new EmailRow(
                    email.getId(),
                    email.getSubject(),
                    email.getSenderName() == null || email.getSenderName().isBlank()
                            ? email.getSenderAddress()
                            : email.getSenderName(),
                    email.getSentAt() == null ? null : email.getSentAt().toString(),
                    stage.name(),
                    stage.label()));
        }
        return ResponseEntity.ok(new OrderDetail(rowOf(found.get()), story));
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

    private OrderRow rowOf(Order order) {
        Stage stage = order.getStage() == null ? Stage.UNKNOWN : order.getStage();
        boolean quiet = !stage.finished() && !order.isDelivered() && hasGoneQuiet(order);
        return new OrderRow(
                order.getId(),
                order.getShopName(),
                order.getTitle(),
                order.getOrderNumber(),
                order.getTotal(),
                order.getExpectedFrom(),
                order.getExpectedTo(),
                order.getSortDate(),
                order.isDeliveryDateAssumed(),
                // A hand-marked order reads as delivered, because that is what the reader said. Long
                // silence gets its own neutral state instead of the last thing a shop happened to
                // say, because "On its way" is a poor description of an order nobody has mentioned
                // since 2022.
                stateOf(order, stage, quiet),
                labelOf(order, stage, quiet),
                order.isDelivered(),
                order.getMarkedDeliveredAt() != null,
                order.readerSaysNotHere(),
                stage.finished(),
                quiet,
                order.getEmailCount(),
                order.getImageUrl() == null || order.getImageUrl().isBlank()
                        ? null
                        : "/api/orders/" + order.getId() + "/image",
                parcelsOf(order.getId()));
    }

    private static String stateOf(Order order, Stage stage, boolean quiet) {
        // Checked before everything else, because it exists precisely to contradict what follows.
        if (order.readerSaysNotHere()) {
            return "NOT_HERE";
        }
        if (order.getMarkedDeliveredAt() != null && !stage.finished()) {
            return "DELIVERED";
        }
        return quiet ? "QUIET" : stage.name();
    }

    private static String labelOf(Order order, Stage stage, boolean quiet) {
        // Says who claimed what, rather than picking a winner: the shop's mail said it arrived, and
        // the reader says it did not. Both of those are worth seeing at a glance, and "Missing" on
        // its own would hide the half of it that explains why the order looks settled elsewhere.
        if (order.readerSaysNotHere()) {
            return stage.finished() ? "Said delivered · never arrived" : "Never arrived";
        }
        if (order.getMarkedDeliveredAt() != null && !stage.finished()) {
            return "Delivered";
        }
        return quiet ? "Went quiet" : stage.label();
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
    @PostMapping("/api/orders/{id}/delivered")
    public ResponseEntity<OrderRow> markDelivered(@PathVariable Long id) {
        return setMark(id, Instant.now());
    }

    /** Undo — for a row ticked off by mistake. */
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
    @PostMapping("/api/orders/{id}/not-delivered")
    public ResponseEntity<OrderRow> markNotDelivered(@PathVariable Long id) {
        return setNotHere(id, Instant.now());
    }

    /** Undo, for either kind of mark: back to whatever the emails say. */
    @DeleteMapping("/api/orders/{id}/not-delivered")
    public ResponseEntity<OrderRow> unmarkNotDelivered(@PathVariable Long id) {
        return setNotHere(id, null);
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

    private ResponseEntity<OrderRow> update(Long id, java.util.function.Consumer<Order> change) {
        Optional<Order> found = orders.findById(id);
        if (found.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        Order order = found.get();
        change.accept(order);
        orders.save(order);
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
    private List<Parcel> parcelsOf(Long orderId) {
        Map<String, String> carrierByNumber = new LinkedHashMap<>();
        for (ReceivedEmail email : emails.findByOrderIdOrderBySentAtAscIdAsc(orderId)) {
            for (TrackingNumber tracking : OrderAssembler.parseTracking(email.getTrackingNumbers())) {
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

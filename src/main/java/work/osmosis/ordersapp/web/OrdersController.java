package work.osmosis.ordersapp.web;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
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

    public OrdersController(OrderRepository orders, ReceivedEmailRepository emails) {
        this.orders = orders;
        this.emails = emails;
    }

    /** One row of the timeline. */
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
            int emailCount,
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
        for (Order order : orders.findAllByOrderBySortDateAscIdAsc()) {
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

    private OrderRow rowOf(Order order) {
        Stage stage = order.getStage() == null ? Stage.UNKNOWN : order.getStage();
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
                stage.name(),
                stage.label(),
                stage.finished(),
                order.getEmailCount(),
                parcelsOf(order.getId()));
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
                parcels.add(new Parcel(carrier, number, new TrackingNumber(carrier, number).trackingUrl())));
        return parcels;
    }
}

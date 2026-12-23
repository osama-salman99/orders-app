package work.osmosis.ordersapp.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import work.osmosis.ordersapp.domain.ReceivedEmail;
import work.osmosis.ordersapp.domain.ReceivedEmailRepository;

/**
 * A shop's own shipping notice that brings the parcel number and leaves out the order number belongs
 * to that shop's order still waiting for a parcel, and takes the carrier's messages about the parcel
 * with it. One purchase, one row.
 */
@SpringBootTest(properties = {"management.server.port=0",
        "spring.datasource.url=jdbc:h2:mem:orders-notice-test", "spring.datasource.username=sa",
        "spring.datasource.password=", "orders.ingest-token=notice-test-ingest",
        "orders.archive-dir=build/test-data/notice/archive", "orders.image-dir=build/test-data/notice/images",
        "orders.marks-file=build/test-data/notice/reader-marks.json"})
class ShippingNoticeJoinsItsOrderTest {

    @Autowired private OrderAssembler assembler;
    @Autowired private ReceivedEmailRepository emails;

    private Long file(String sender, String subject, String body, Instant sent) {
        ReceivedEmail email = new ReceivedEmail("<" + subject.hashCode() + sent + sender + "@test>", subject, "Shop",
                sender, sent, sent, null, body);
        Long id = emails.save(email).getId();
        assembler.process(id);
        Long orderId = emails.findById(id).orElseThrow().getOrderId();
        assertNotNull(orderId, "read as an order: " + subject);
        return id;
    }

    private Long orderOf(Long emailId) {
        return emails.findById(emailId).orElseThrow().getOrderId();
    }

    private Long confirmation(String sender, String number, Instant sent) {
        return file(sender, "Order #" + number + " confirmed",
                "Thank you for your purchase!\nOrder #" + number + "\nTotal: € 59,90\n", sent);
    }

    /** The shop's own notice: a parcel number and not a word about which order. */
    private Long trackAndTrace(String sender, String barcode, Instant sent) {
        return file(sender, "Track & Trace",
                "Your parcel has been handed to PostNL.\nTrack & Trace: " + barcode + "\n", sent);
    }

    private Long fromPostnl(String barcode, Instant sent) {
        return file("noreply@postnl.nl", "Onderweg met je pakket",
                "Je pakket is onderweg.\nTrack & Trace: " + barcode + "\n", sent);
    }

    @Test
    void theNoticeJoinsTheOrderWaitingForItsParcel() {
        Instant t = Instant.parse("2026-06-01T10:00:00Z");
        Long order = confirmation("noreply@lamps.example", "7710", t);
        Long notice = trackAndTrace("noreply@lamps.example", "3SLAMP100000001", t.plus(Duration.ofDays(2)));
        assertEquals(orderOf(order), orderOf(notice));
        // The carrier's later messages follow the barcode to the same order.
        Long carrier = fromPostnl("3SLAMP100000001", t.plus(Duration.ofDays(3)));
        assertEquals(orderOf(order), orderOf(carrier));
    }

    @Test
    void aNoticeAlreadyFiledWithTheCarriersMailBringsItAlong() {
        // How it stood before the rule existed: the carrier's mail and the notice were one order,
        // beside the purchase. Reading the notice again must close that gap.
        Instant t = Instant.parse("2026-06-10T10:00:00Z");
        Long order = confirmation("noreply@chairs.example", "7720", t);
        Long carrier = fromPostnl("3SCHAIR10000002", t.plus(Duration.ofDays(2)));
        assertNotEquals(orderOf(order), orderOf(carrier));
        Long notice = trackAndTrace("noreply@chairs.example", "3SCHAIR10000002", t.plus(Duration.ofDays(2)).plusSeconds(60));
        assertEquals(orderOf(order), orderOf(notice));
        assertEquals(orderOf(order), orderOf(carrier));
        // And reading it once more changes nothing.
        assembler.process(notice);
        assertEquals(orderOf(order), orderOf(notice));
        assertEquals(orderOf(order), orderOf(carrier));
    }

    @Test
    void aShippingServicesNoticeFiledWithTheCarriersMailBringsItAlong() {
        // The same gap, with the notice sent for the shop by a shipping service under the shop's name.
        Instant t = Instant.parse("2026-06-15T10:00:00Z");
        Long order = confirmation("noreply@stools.example", "7725", t);
        Long carrier = fromPostnl("3SSTOOL10000007", t.plus(Duration.ofDays(2)));
        assertNotEquals(orderOf(order), orderOf(carrier));
        ReceivedEmail sent = new ReceivedEmail("<service-notice@test>", "stools.example - Track & Trace",
                "stools.example", "noreply@myparcel.nl", t.plus(Duration.ofDays(2)).plusSeconds(60),
                t.plus(Duration.ofDays(2)).plusSeconds(60), null,
                "Your parcel has been handed to PostNL.\nTrack & Trace: 3SSTOOL10000007\n");
        Long notice = emails.save(sent).getId();
        assembler.process(notice);
        assertEquals(orderOf(order), orderOf(notice));
        assertEquals(orderOf(order), orderOf(carrier));
        assembler.process(notice);
        assertEquals(orderOf(order), orderOf(notice));
        assertEquals(orderOf(order), orderOf(carrier));
    }

    @Test
    void withTwoOrdersWaitingEachGetsAParcel() {
        Instant t = Instant.parse("2026-06-20T10:00:00Z");
        Long first = confirmation("noreply@rugs.example", "7730", t);
        Long second = confirmation("noreply@rugs.example", "7731", t.plus(Duration.ofDays(1)));
        Long notice = trackAndTrace("noreply@rugs.example", "3SRUGS100000003", t.plus(Duration.ofDays(2)));
        Long other = trackAndTrace("noreply@rugs.example", "3SRUGS100000008", t.plus(Duration.ofDays(3)));
        assertNotEquals(orderOf(first), orderOf(second));
        assertEquals(orderOf(second), orderOf(notice));
        assertEquals(orderOf(first), orderOf(other));
    }

    @Test
    void anOrderThatAlreadyHasItsParcelIsNotGivenAnother() {
        Instant t = Instant.parse("2026-07-01T10:00:00Z");
        Long order = confirmation("noreply@desks.example", "7740", t);
        file("noreply@desks.example", "Order #7740 has shipped",
                "Your order #7740 has shipped.\nTrack & Trace: 3SDESK100000004\n", t.plus(Duration.ofDays(1)));
        Long notice = trackAndTrace("noreply@desks.example", "3SDESK100000005", t.plus(Duration.ofDays(2)));
        assertNotEquals(orderOf(order), orderOf(notice));
    }

    @Test
    void anOrderAlreadyDeliveredIsNotJoined() {
        Instant t = Instant.parse("2026-07-10T10:00:00Z");
        Long order = confirmation("noreply@vases.example", "7750", t);
        file("noreply@vases.example", "Order #7750 has been delivered",
                "Your order #7750 has been delivered.\n", t.plus(Duration.ofDays(3)));
        Long notice = trackAndTrace("noreply@vases.example", "3SVASE100000006", t.plus(Duration.ofDays(5)));
        assertNotEquals(orderOf(order), orderOf(notice));
    }
}

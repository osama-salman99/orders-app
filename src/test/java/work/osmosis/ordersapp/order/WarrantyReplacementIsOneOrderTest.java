package work.osmosis.ordersapp.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import work.osmosis.ordersapp.domain.Order;
import work.osmosis.ordersapp.domain.OrderRepository;
import work.osmosis.ordersapp.domain.ReceivedEmail;
import work.osmosis.ordersapp.domain.ReceivedEmailRepository;
import work.osmosis.ordersapp.extract.Stage;

/**
 * A maker's three emails about a warranty replacement, filed by the mailbox under customer support
 * and so found outside the Orders label: one order on its way, named, dated and with its parcel, and
 * shown without a question because the rules know the shop. The numbers are made up.
 */
@SpringBootTest(properties = {"SSO_SIGNING_KEY=warranty-test-key", "management.server.port=0",
        "spring.datasource.url=jdbc:h2:mem:orders-warranty-test", "spring.datasource.username=sa",
        "spring.datasource.password=", "orders.ingest-token=warranty-test-ingest",
        "orders.archive-dir=build/test-data/warranty/archive", "orders.image-dir=build/test-data/warranty/images",
        "orders.marks-file=build/test-data/warranty/reader-marks.json"})
class WarrantyReplacementIsOneOrderTest {

    @Autowired private OrderAssembler assembler;
    @Autowired private ReceivedEmailRepository emails;
    @Autowired private OrderRepository orders;
    @Autowired private work.osmosis.ordersapp.domain.KnownSenderRepository knownSenders;
    @Autowired private KnownSenders known;

    private int filed;

    private Long outside(String sender, String subject, String body, Instant sent) {
        ReceivedEmail email = new ReceivedEmail("<" + (++filed) + "@warranty.test>", subject, "Acme", sender, sent,
                sent, "outside/2026/12/12345678T100000-" + filed + ".eml", body);
        Long id = emails.save(email).getId();
        assembler.process(id);
        return id;
    }

    @Test
    void threeEmailsFoundOutsideTheLabelMakeOneOrderOnItsWay() {
        // The reader has named the maker as a shop in the database.
        knownSenders.save(new work.osmosis.ordersapp.domain.KnownSender("acme-electronics.example", "Acme", "shop"));
        known.reload();
        Instant t = Instant.parse("2026-12-03T10:00:00Z");
        Long granted = outside("noreply@acme-electronics.example", "Acme Warranty Replacement Confirmation Email", """
                Hi Sam,
                Thank you for contacting us about getting a replacement for the product you purchased.
                Your Replacement Merchandise Authorization (RMA) number is 2345678901.
                Please check your order details for accurate processing:
                Case Number: 34567890
                Replacement Product Description:
                CABLE,USB,C,2M,TEST CABLE,XY
                Part Number: TST062zy-XY
                Quantity: 1
                """, t);
        Long processed = outside("care@acme-electronics.example", "Your replacement request has been processed Case # 34567890", """
                Hello Sam,
                We would like to inform you that your replacement request has been processed with reference \
                number 34567890. Once shipped, allow 7-14 business days for you to receive the replacement unit.
                """, t.plus(Duration.ofMinutes(1)));
        Long shipped = outside("noreply@acme-electronics.example", "Your Acme Warranty Replacement Has Shipped - 2345678901", """
                Dear Sam
                Your replacement has shipped. You may track your package here:
                45678901234
                Replacement Merchandise Authorization number (RMA) is 2345678901
                Case Number:34567890
                Shipping Type:DHLC-Parcel-DHLENDUSER
                Replacement Product Description:CABLE,USB,C,2M,TEST CABLE,XY
                """, t.plus(Duration.ofDays(1)));

        Long orderId = emails.findById(shipped).orElseThrow().getOrderId();
        assertNotNull(orderId);
        assertEquals(orderId, emails.findById(granted).orElseThrow().getOrderId());
        assertEquals(orderId, emails.findById(processed).orElseThrow().getOrderId());

        Order order = orders.findById(orderId).orElseThrow();
        assertFalse(order.isInQuestion(), "the rules name the shop, so nothing is asked");
        assertEquals("Acme", order.getShopName());
        assertEquals(Stage.SHIPPED, order.getStage());
        assertEquals("CABLE, USB, C, 2M, TEST CABLE, XY", order.getTitle());
        assertEquals(LocalDate.of(2026, 12, 14), order.getExpectedFrom());
        assertEquals(LocalDate.of(2026, 12, 23), order.getExpectedTo());
        assertEquals("DHL:45678901234", emails.findById(shipped).orElseThrow().getTrackingNumbers());
    }
}

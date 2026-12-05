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
 * An invoice that states only its own invoice number is paperwork for a purchase already on the
 * page, not a second purchase. It belongs to the shop's one recent order.
 */
@SpringBootTest(properties = {"SSO_SIGNING_KEY=invoice-test-key", "management.server.port=0",
        "spring.datasource.url=jdbc:h2:mem:orders-invoice-test", "spring.datasource.username=sa",
        "spring.datasource.password=", "orders.ingest-token=invoice-test-ingest",
        "orders.archive-dir=build/test-data/invoice/archive", "orders.image-dir=build/test-data/invoice/images",
        "orders.marks-file=build/test-data/invoice/reader-marks.json"})
class InvoiceJoinsItsOrderTest {

    @Autowired private OrderAssembler assembler;
    @Autowired private ReceivedEmailRepository emails;
    @Autowired private work.osmosis.ordersapp.domain.OrderRepository orders;

    private Long file(String sender, String subject, String body, Instant sent) {
        ReceivedEmail email = new ReceivedEmail("<" + subject.hashCode() + sent + sender + "@test>", subject, "Shop",
                sender, sent, sent, null, body);
        Long id = emails.save(email).getId();
        assembler.process(id);
        assertNotNull(emails.findById(id).orElseThrow().getOrderId(), "read as an order: " + subject);
        return id;
    }

    private Long orderOf(Long emailId) {
        return emails.findById(emailId).orElseThrow().getOrderId();
    }

    private Long confirmation(String sender, String number, Instant sent) {
        return file(sender, "Order #" + number + " confirmed",
                "Thank you for your purchase!\nOrder #" + number + "\nTotal: € 59,90\n", sent);
    }

    /** The shop's copy of the invoice: its own invoice number and not a word about which order. */
    private Long invoice(String sender, String number, Instant sent) {
        return file(sender, "This is your invoice #" + number,
                "You asked for a copy of your invoice #" + number + ". We have attached it to this email.\n", sent);
    }

    @Test
    void theInvoiceJoinsTheShopsOneRecentOrder() {
        Instant t = Instant.parse("2026-08-01T10:00:00Z");
        Long order = confirmation("noreply@ovens.example", "8810", t);
        Long invoice = invoice("noreply@ovens.example", "1234567", t.plus(Duration.ofDays(2)));
        assertEquals(orderOf(order), orderOf(invoice));
        // Reading it again leaves it there.
        assembler.process(invoice);
        assertEquals(orderOf(order), orderOf(invoice));
    }

    @Test
    void anOrderAlreadyDeliveredStillTakesItsInvoice() {
        Instant t = Instant.parse("2026-08-10T10:00:00Z");
        Long order = confirmation("noreply@fridges.example", "8820", t);
        file("noreply@fridges.example", "Order #8820 has been delivered",
                "Your order #8820 has been delivered.\n", t.plus(Duration.ofDays(3)));
        Long invoice = invoice("noreply@fridges.example", "2345678", t.plus(Duration.ofDays(4)));
        assertEquals(orderOf(order), orderOf(invoice));
    }

    @Test
    void withTwoRecentOrdersItStaysOnItsOwn() {
        Instant t = Instant.parse("2026-08-20T10:00:00Z");
        Long first = confirmation("noreply@kettles.example", "8830", t);
        Long second = confirmation("noreply@kettles.example", "8831", t.plus(Duration.ofDays(1)));
        Long invoice = invoice("noreply@kettles.example", "3456789", t.plus(Duration.ofDays(2)));
        assertNotEquals(orderOf(first), orderOf(invoice));
        assertNotEquals(orderOf(second), orderOf(invoice));
    }

    @Test
    void aBillThatComesEveryMonthDoesNotChainOntoTheLast() {
        // Nothing but invoices: each is the only email its purchase sent, and stays an entry of its own.
        Instant t = Instant.parse("2026-08-25T10:00:00Z");
        Long first = invoice("noreply@plumber.example", "4567890", t);
        Long second = invoice("noreply@plumber.example", "5678901", t.plus(Duration.ofDays(20)));
        assertNotEquals(orderOf(first), orderOf(second));
    }

    @Test
    void anOrderFromLongAgoIsNotJoined() {
        Instant t = Instant.parse("2026-09-01T10:00:00Z");
        Long order = confirmation("noreply@toasters.example", "8840", t);
        Long invoice = invoice("noreply@toasters.example", "6789012", t.plus(Duration.ofDays(45)));
        assertNotEquals(orderOf(order), orderOf(invoice));
    }

    @Test
    void anotherShopsOrderIsNotJoined() {
        Instant t = Instant.parse("2026-09-10T10:00:00Z");
        Long order = confirmation("noreply@mixers.example", "8850", t);
        Long invoice = invoice("noreply@blenders.example", "5550005", t.plus(Duration.ofDays(1)));
        assertNotEquals(orderOf(order), orderOf(invoice));
    }

    @Test
    void aTillInvoiceAndItsPaymentAreOnePurchaseAlreadyInHand() {
        // Bought from the delivery crew at the door: a payment request named by its invoice number,
        // the payment receipt, and the till invoice naming the invoice and the order number.
        Instant t = Instant.parse("2026-09-20T10:00:00Z");
        Long request = file("noreply@store-a.example", "Finish your order 7890123",
                "Hi,\nYou purchased an extra product or service during the delivery of your order. The invoice can "
                        + "be found in the attachment. Pay the amount of € 19.99 within 14 days via the button below.\n"
                        + "Complete your order\n", t);
        Long paid = file("noreply@store-a.example", "Thank you for your payment",
                "Hi,\nWe've received your payment of € 19.99 with invoice number 7890123 in good order.\n", t.plusSeconds(120));
        Long till = file("noreply@store-a.example", "This is the invoice for your order 89012",
                "Hi,\nThank you for visiting our store in town. In the attachment, you can find the invoice "
                        + "(7890123) of your order with order number 89012.\nEnjoy your purchase!\n", t.plusSeconds(60));
        assertEquals(orderOf(request), orderOf(paid));
        assertEquals(orderOf(request), orderOf(till));
        assertEquals(work.osmosis.ordersapp.extract.Stage.DELIVERED,
                orders.findById(orderOf(till)).orElseThrow().getStage());
    }

    @Test
    void anExtraBoughtAtTheDoorJoinsTheOrderBeingDelivered() {
        Instant t = Instant.parse("2026-09-25T08:00:00Z");
        Long order = confirmation("noreply@store-b.example", "90123", t);
        file("noreply@store-b.example", "Your order 90123 is out for delivery",
                "Your order 90123 is out for delivery today.\n", t.plus(Duration.ofDays(2)));
        Instant door = t.plus(Duration.ofDays(2)).plus(Duration.ofHours(3));
        Long request = file("noreply@store-b.example", "Finish your order 1357913",
                "Hi,\nYou purchased an extra product or service during the delivery of your order. The invoice can "
                        + "be found in the attachment. Pay the amount of € 19.99 within 14 days.\n", door);
        Long delivered = file("noreply@store-b.example", "Your order was delivered.",
                "Your order with order number 90123 has been delivered.\n", door.plusSeconds(60));
        Long till = file("noreply@store-b.example", "This is the invoice for your order 24680",
                "Hi,\nThank you for visiting our store in town. In the attachment, you can find the invoice "
                        + "(1357913) of your order with order number 24680.\n", door.plusSeconds(90));
        assertEquals(orderOf(order), orderOf(request), "the request");
        assertEquals(orderOf(order), orderOf(delivered), "the delivery");
        assertEquals(orderOf(order), orderOf(till), "the till invoice");
        var o = orders.findById(orderOf(order)).orElseThrow();
        assertEquals(work.osmosis.ordersapp.extract.Stage.DELIVERED, o.getStage());
        assertEquals("90123", o.getOrderNumber());
    }
}

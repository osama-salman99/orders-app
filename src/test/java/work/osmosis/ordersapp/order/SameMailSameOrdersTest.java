package work.osmosis.ordersapp.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import work.osmosis.ordersapp.domain.Order;
import work.osmosis.ordersapp.domain.OrderClaimRepository;
import work.osmosis.ordersapp.domain.OrderRepository;
import work.osmosis.ordersapp.domain.ReceivedEmail;
import work.osmosis.ordersapp.domain.ReceivedEmailRepository;

/**
 * The same mail always makes the same orders: whichever email was taken in first, and however often
 * it is all read again. What the reader marked on an order goes with it when orders join.
 */
@SpringBootTest(properties = {"management.server.port=0",
        "spring.datasource.url=jdbc:h2:mem:orders-same-mail-test", "spring.datasource.username=sa",
        "spring.datasource.password=", "orders.ingest-token=same-mail-test-ingest",
        "orders.archive-dir=build/test-data/same-mail/archive", "orders.image-dir=build/test-data/same-mail/images",
        "orders.marks-file=build/test-data/same-mail/reader-marks.json"})
class SameMailSameOrdersTest {

    @Autowired private OrderAssembler assembler;
    @Autowired private ReceivedEmailRepository emails;
    @Autowired private OrderRepository orders;
    @Autowired private OrderClaimRepository claims;

    private Long file(String sender, String subject, String body, Instant sent) {
        ReceivedEmail email = new ReceivedEmail("<" + subject.hashCode() + sent + sender + "@test>", subject, "Shop",
                sender, sent, sent, null, body);
        Long id = emails.save(email).getId();
        assembler.process(id);
        assertNotNull(orderOf(id), "read as an order: " + subject);
        return id;
    }

    private Long orderOf(Long emailId) {
        return emails.findById(emailId).orElseThrow().getOrderId();
    }

    private Long confirmation(String sender, String number, Instant sent) {
        return file(sender, "Order #" + number + " confirmed",
                "Thank you for your purchase!\nOrder #" + number + "\nWe're getting your order ready to be"
                        + " shipped.\nTotal: € 120,00\n", sent);
    }

    private Long thankYou(String sender, Instant sent) {
        return file(sender, "Thanks so much for your order!",
                "Thanks so much for your order! We are preparing your order and will let you know when"
                        + " it ships.\n", sent);
    }

    @Test
    void mailTakenInOutOfOrderMakesTheSameOrderAsMailTakenInAsSent() {
        // The thank-you note follows the confirmation by an hour and a half, which joins the two. The
        // mailbox handed the note over first.
        Instant t = Instant.parse("2026-10-17T11:42:00Z");
        Long note = thankYou("store@lockers.example", t.plusSeconds(90 * 60));
        Long order = confirmation("store@lockers.example", "7861", t);
        assertEquals(orderOf(order), orderOf(note));

        // Reading it all again, in the order the emails were stored, changes nothing.
        assembler.process(note);
        assembler.process(order);
        assertEquals(orderOf(order), orderOf(note));
    }

    @Test
    void ordersThatTurnOutToBeOneKeepTheReadersMarkAndLoseTheOldNumber() {
        Instant t = Instant.parse("2026-11-02T09:00:00Z");
        Long first = confirmation("store@hinges.example", "7871", t);
        Long second = confirmation("store@hinges.example", "7872", t.plusSeconds(3 * 86400));
        assertNotEquals(orderOf(first), orderOf(second));
        Long gone = orderOf(second);
        Order marked = orders.findById(gone).orElseThrow();
        Instant tick = t.plusSeconds(5 * 86400);
        marked.setMarkedDeliveredAt(tick);
        orders.save(marked);

        // Better rules read the second email as quoting the first one's number after all.
        ReceivedEmail email = emails.findById(second).orElseThrow();
        email.setExtracted(email.getShopKey(), email.getShopName(), false, "7871", null, email.getTotal(),
                null, null, null, null, email.getStage());
        emails.save(email);
        assembler.process(first);

        Long kept = orderOf(first);
        assertEquals(kept, orderOf(second));
        assertFalse(orders.findById(gone).isPresent(), "the second order is gone");
        assertEquals(tick, orders.findById(kept).orElseThrow().getMarkedDeliveredAt(), "the reader's tick came along");
        assertTrue(claims.findByClaimIn(List.of("order:hinges.example:7872")).isEmpty(),
                "nothing is left holding the number no email quotes any more");

        // And when the rules change their mind again, the two come apart, each with its own number.
        email = emails.findById(second).orElseThrow();
        email.setExtracted(email.getShopKey(), email.getShopName(), false, "7872", null, email.getTotal(),
                null, null, null, null, email.getStage());
        emails.save(email);
        assembler.process(first);
        assertNotEquals(orderOf(first), orderOf(second));
        assertEquals(kept, orderOf(first), "the older order keeps its place");
    }
}

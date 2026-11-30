package work.osmosis.ordersapp.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import work.osmosis.ordersapp.domain.ReceivedEmail;
import work.osmosis.ordersapp.domain.ReceivedEmailRepository;

/**
 * A shop's numberless "thank you for your order" sent just after the confirmation belongs to that
 * order, not next to it as a blank order of its own — unless two orders of the shop are that close.
 */
@SpringBootTest(properties = {"SSO_SIGNING_KEY=follow-up-test-key", "management.server.port=0",
        "spring.datasource.url=jdbc:h2:mem:orders-follow-up-test", "spring.datasource.username=sa",
        "spring.datasource.password=", "orders.ingest-token=follow-up-test-ingest",
        "orders.archive-dir=build/test-data/follow-up/archive", "orders.image-dir=build/test-data/follow-up/images",
        "orders.marks-file=build/test-data/follow-up/reader-marks.json"})
class FollowUpJoinsOrderTest {

    @Autowired private OrderAssembler assembler;
    @Autowired private ReceivedEmailRepository emails;

    private Long file(String sender, String subject, String body, Instant sent) {
        ReceivedEmail email = new ReceivedEmail("<" + subject.hashCode() + sent + "@test>", subject, "Shop",
                sender, sent, sent, null, body);
        Long id = emails.save(email).getId();
        assembler.process(id);
        Long orderId = emails.findById(id).orElseThrow().getOrderId();
        assertNotNull(orderId, "read as an order: " + subject);
        return orderId;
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
    void aThankYouRightAfterTheConfirmationJoinsIt() {
        Instant t = Instant.parse("2026-10-17T11:42:00Z");
        Long order = confirmation("store@keys.example", "7761", t);
        assertEquals(order, thankYou("store@keys.example", t.plusSeconds(90 * 60)));
    }

    @Test
    void withTwoOrdersThatCloseItStaysOnItsOwn() {
        Instant t = Instant.parse("2026-10-20T11:42:00Z");
        Long first = confirmation("store@boards.example", "8801", t);
        Long second = confirmation("store@boards.example", "8802", t.plusSeconds(600));
        assertNotEquals(first, second);
        Long alone = thankYou("store@boards.example", t.plusSeconds(1200));
        assertNotEquals(first, alone);
        assertNotEquals(second, alone);
    }
}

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
 * A shop that confirms one return in two emails, one without the parcel and one with only its
 * label, shows one return, not two.
 */
@SpringBootTest(properties = {"SSO_SIGNING_KEY=return-halves-test-key", "management.server.port=0",
        "spring.datasource.url=jdbc:h2:mem:orders-return-halves-test", "spring.datasource.username=sa",
        "spring.datasource.password=", "orders.ingest-token=return-halves-test-ingest",
        "orders.archive-dir=build/test-data/return-halves/archive", "orders.image-dir=build/test-data/return-halves/images",
        "orders.marks-file=build/test-data/return-halves/reader-marks.json"})
class ReturnHalvesJoinTest {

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

    private Long confirmed(String sender, Instant sent) {
        return file(sender, "Order return confirmation",
                "Thank you, your return has been confirmed.\nReturn number: ABCD-EF1G\n", sent);
    }

    private Long registered(String sender, String label, Instant sent) {
        return file(sender, "Your return has been registered",
                "Return confirmed. Drop off the return parcel at a PostNL point.\nBarcode: " + label + "\n", sent);
    }

    @Test
    void theTwoHalvesOfOneReturnMeet() {
        Instant t = Instant.parse("2026-05-01T06:43:00Z");
        Long confirmedAt = confirmed("noreply@furniture.example", t);
        assertEquals(confirmedAt, registered("noreply@furniture.example", "3SEAXA1234567", t.plusSeconds(60)));
    }

    @Test
    void returnsHoursApartStayApart() {
        Instant t = Instant.parse("2026-05-03T09:32:00Z");
        Long first = confirmed("noreply@lamps.example", t);
        assertNotEquals(first, registered("noreply@lamps.example", "3SEAXA7654321", t.plus(Duration.ofHours(1))));
    }
}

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
 * A delivery company that quotes the same long reference as the shop is writing about the same
 * parcel. Budbee's "Order nummer" is the parcel number bol gave in its own pick-up email: one
 * purchase, one row, whichever email arrives first.
 */
@SpringBootTest(properties = {"management.server.port=0",
        "spring.datasource.url=jdbc:h2:mem:orders-carrier-ref-test", "spring.datasource.username=sa",
        "spring.datasource.password=", "orders.ingest-token=carrier-ref-test-ingest",
        "orders.archive-dir=build/test-data/carrier-ref/archive", "orders.image-dir=build/test-data/carrier-ref/images",
        "orders.marks-file=build/test-data/carrier-ref/reader-marks.json"})
class CarrierReferenceJoinsOrderTest {

    @Autowired private OrderAssembler assembler;
    @Autowired private ReceivedEmailRepository emails;

    private Long file(String sender, String name, String subject, String body, Instant sent) {
        ReceivedEmail email = new ReceivedEmail("<" + subject.hashCode() + sent + sender + "@test>", subject, name,
                sender, sent, sent, null, body);
        Long id = emails.save(email).getId();
        assembler.process(id);
        assertNotNull(emails.findById(id).orElseThrow().getOrderId(), "read as an order: " + subject);
        return id;
    }

    private Long orderOf(Long emailId) {
        return emails.findById(emailId).orElseThrow().getOrderId();
    }

    private Long confirmation(String shop, String number, Instant sent) {
        return file("noreply@" + shop, "Shop", "Bedankt voor je bestelling",
                "Bedankt voor je bestelling!\nBestelnummer: " + number + "\nTotaal: € 39,99\n", sent);
    }

    private Long pickUpNotice(String shop, String number, String parcel, Instant sent) {
        return file("noreply@" + shop, "Shop", "Op donderdag kun je je pakket afhalen",
                "Je pakket ligt donderdag klaar.\nBestelnummer: " + number + "\nTrack & Trace: " + parcel + "\n", sent);
    }

    /** Budbee's registration email as it is written: the reference comes last, under "Order nummer". */
    private Long fromBudbee(String reference, Instant sent) {
        return file("no-reply@notifications.budbee.com", "Budbee", "Je bestelling van bol is nu geregistreerd bij Budbee",
                "Er wordt binnenkort een pakket van bol naar een Budbee Box verzonden.\n\nTraceer mijn pakket\n\n"
                        + "Bedankt dat je Budbee gebruikt\n\nOrder nummer\n\n" + reference + "\n", sent);
    }

    @Test
    void theCarriersReferenceJoinsTheShopsParcel() {
        Instant t = Instant.parse("2026-06-01T10:00:00Z");
        Long order = confirmation("bol.example", "C111A2BCDE", t);
        Long notice = pickUpNotice("bol.example", "C111A2BCDE", "556600112233445566", t.plus(Duration.ofHours(10)));
        assertEquals(orderOf(order), orderOf(notice));
        Long carrier = fromBudbee("556600112233445566", t.plus(Duration.ofHours(10)).plusSeconds(2));
        assertEquals(orderOf(order), orderOf(carrier));
    }

    @Test
    void theShopsParcelFindsTheCarriersEarlierEmail() {
        // Budbee's email landed two seconds before bol's, as it did on the day.
        Instant t = Instant.parse("2026-06-05T10:00:00Z");
        Long order = confirmation("shop-two.example", "C222A2BCDE", t);
        Long carrier = fromBudbee("556600112233440000", t.plus(Duration.ofHours(10)));
        Long notice = pickUpNotice("shop-two.example", "C222A2BCDE", "556600112233440000",
                t.plus(Duration.ofHours(10)).plusSeconds(2));
        assertEquals(orderOf(order), orderOf(notice));
        assertEquals(orderOf(order), orderOf(carrier));
        // Reading them again changes nothing.
        assembler.process(carrier);
        assembler.process(notice);
        assertEquals(orderOf(order), orderOf(carrier));
        assertEquals(orderOf(order), orderOf(notice));
    }

    @Test
    void aCarrierQuotingTheShopsOrderNumberJoinsIt() {
        Instant t = Instant.parse("2026-06-10T10:00:00Z");
        Long order = confirmation("lamps.example", "LMP20260610", t);
        Long carrier = fromBudbee("LMP20260610", t.plus(Duration.ofDays(1)));
        assertEquals(orderOf(order), orderOf(carrier));
    }

    @Test
    void theShopsOrderNumberFindsTheCarrierThatQuotedItFirst() {
        Instant t = Instant.parse("2026-06-15T10:00:00Z");
        Long carrier = fromBudbee("RUG20260615", t);
        Long order = confirmation("rugs.example", "RUG20260615", t.plus(Duration.ofMinutes(5)));
        assertEquals(orderOf(order), orderOf(carrier));
    }

    @Test
    void aShortReferenceIsNotEnoughToJoin() {
        Instant t = Instant.parse("2026-06-20T10:00:00Z");
        Long order = confirmation("chairs.example", "4711", t);
        Long carrier = fromBudbee("4711", t.plus(Duration.ofDays(1)));
        assertNotEquals(orderOf(order), orderOf(carrier));
    }

    @Test
    void twoShopsWithTheSameNumberStayApart() {
        // Only a carrier's reference is matched across; two shops' own numbers never are.
        Instant t = Instant.parse("2026-06-25T10:00:00Z");
        Long first = confirmation("pots.example", "PAN20260625", t);
        Long second = confirmation("pans.example", "PAN20260625", t.plus(Duration.ofDays(1)));
        assertNotEquals(orderOf(first), orderOf(second));
    }
}

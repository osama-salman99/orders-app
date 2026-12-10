package work.osmosis.ordersapp.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import work.osmosis.ordersapp.domain.KnownSender;
import work.osmosis.ordersapp.domain.KnownSenderRepository;
import work.osmosis.ordersapp.extract.ExampleSenders;
import work.osmosis.ordersapp.extract.Senders;

/** The known senders are rows in the database, and the rules follow them. */
@SpringBootTest(properties = {"SSO_SIGNING_KEY=known-test-key", "management.server.port=0",
        "spring.datasource.url=jdbc:h2:mem:orders-known-test", "spring.datasource.username=sa",
        "spring.datasource.password=", "orders.ingest-token=known-test-ingest",
        "orders.archive-dir=build/test-data/known/archive", "orders.image-dir=build/test-data/known/images",
        "orders.marks-file=build/test-data/known/reader-marks.json"})
class KnownSendersTest {

    @Autowired private KnownSenderRepository rows;
    @Autowired private KnownSenders known;

    @AfterEach
    void putTheExamplesBack() {
        rows.deleteAll();
        ExampleSenders.use();
    }

    @Test
    void aRowNamesAShopACarrierOrASenderThatNeverSendsOrders() {
        known.reload();
        assertEquals("Gadgetworld", Senders.identify("orders@mail.gadgetworld.example").name());

        rows.save(new KnownSender("gadgetworld.example", "Gadget World", KnownSender.SHOP));
        rows.save(new KnownSender("Parcelpost.example ", "Parcel Post", KnownSender.CARRIER));
        rows.save(new KnownSender("hosting.example", null, KnownSender.NEVER_AN_ORDER));
        rows.save(new KnownSender("typo.example", "Typo", "shoop"));
        known.reload();

        assertEquals("Gadget World", Senders.identify("orders@mail.gadgetworld.example").name());
        assertTrue(Senders.identify("track@parcelpost.example").carrier());
        assertTrue(Senders.neverOrders("billing@hosting.example"));
        assertFalse(Senders.isKnown("info@typo.example"), "a row of no known kind is left out");
    }
}

package work.osmosis.ordersapp.extract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The code holds no one's shopping list: with nothing in the database, a shop is named after its own
 * address and only the built-in carriers and review services are known.
 */
class NoBuiltInShopsTest {

    @AfterEach
    void putTheExamplesBack() {
        ExampleSenders.use();
    }

    @Test
    void withAnEmptyListAShopIsNamedAfterItsAddress() {
        Senders.use(Map.of(), Map.of(), Set.of());
        assertEquals("Bol", Senders.identify("noreply@bol.com").name());
        assertFalse(Senders.isKnown("noreply@bol.com"));
        assertFalse(Senders.neverOrders("noreply@steampowered.com"));
    }

    @Test
    void theBuiltInCarriersAndReviewServicesStay() {
        Senders.use(Map.of(), Map.of(), Set.of());
        assertTrue(Senders.identify("noreply@postnl.nl").carrier());
        assertTrue(Senders.identify("noreply@dhlparcel.nl").carrier());
        assertTrue(Senders.neverOrders("noreply@trustpilotmail.com"));
    }

    @Test
    void theDatabasesListIsAddedToThem() {
        Senders.use(Map.of("gadgetworld.example", "Gadget World"), Map.of("parcelpost.example", "Parcel Post"),
                Set.of("hosting.example"));
        assertEquals("Gadget World", Senders.identify("orders@mail.gadgetworld.example").name());
        assertTrue(Senders.isKnown("orders@mail.gadgetworld.example"));
        assertTrue(Senders.identify("track@parcelpost.example").carrier());
        assertTrue(Senders.identify("noreply@postnl.nl").carrier());
        assertTrue(Senders.neverOrders("billing@hosting.example"));
        assertTrue(Senders.neverOrders("noreply@trustpilotmail.com"));
    }
}

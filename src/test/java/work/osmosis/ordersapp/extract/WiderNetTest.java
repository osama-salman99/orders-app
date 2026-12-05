package work.osmosis.ordersapp.extract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Which mail outside the Orders label is opened at all. */
class WiderNetTest {

    @org.junit.jupiter.api.BeforeEach
    void knownSenders() {
        ExampleSenders.use();
    }

    private static final List<String> NEVER = List.of("Work", "Money", "Papers", "Private/Example");

    @Test
    void mailUnderNoLabelOrAnOrdinaryOneIsRead() {
        assertTrue(WiderNet.mayRead(List.of(), NEVER));
        assertTrue(WiderNet.mayRead(List.of("Other/Customer Support"), NEVER));
        assertTrue(WiderNet.mayRead(List.of("Newsletters", "Other"), NEVER));
        // Next to a label that is left alone, not under it.
        assertTrue(WiderNet.mayRead(List.of("Private/Other", "Workshop"), NEVER));
    }

    @Test
    void mailUnderALabelToStayOutOfIsNeverRead() {
        assertFalse(WiderNet.mayRead(List.of("Work"), NEVER));
        assertFalse(WiderNet.mayRead(List.of("work/Some Company"), NEVER));
        assertFalse(WiderNet.mayRead(List.of("Money/Some Account"), NEVER));
        assertFalse(WiderNet.mayRead(List.of("Private/Example"), NEVER));
        // One such label is enough, whatever else is on the message.
        assertFalse(WiderNet.mayRead(List.of("Newsletters", "Papers/Letters"), NEVER));
    }

    @Test
    void aShopsOwnMailIsWorthReading() {
        assertTrue(WiderNet.worthReading("Lamp Shop <orders@lamps.example>", "Your replacement has shipped"));
        assertTrue(WiderNet.worthReading("orders@lamps.example", null));
    }

    @Test
    void repliesPeopleAndSendersThatNeverSendOrdersAreNot() {
        assertFalse(WiderNet.worthReading("Lamp Shop <help@lamps.example>", "Re: my order"));
        assertFalse(WiderNet.worthReading("Lamp Shop <help@lamps.example>", "FW: order 12"));
        assertFalse(WiderNet.worthReading("Lamp Shop <help@lamps.example>", "Automatic reply: order"));
        assertFalse(WiderNet.worthReading("A Friend <friend@gmail.com>", "Your parcel"));
        assertFalse(WiderNet.worthReading("Rides Receipts <noreply@rides.example>", "Your order with Rides Food"));
        assertFalse(WiderNet.worthReading("", "Your order"));
    }

    @Test
    void theAddressIsTheOneInTheBrackets() {
        assertEquals("orders@lamps.example", WiderNet.addressOf("\"Lamp Shop\" <Orders@Lamps.example>"));
        assertEquals("orders@lamps.example", WiderNet.addressOf("orders@lamps.example"));
        // A display name that is itself an address does not win over the real one.
        assertEquals("real@lamps.example", WiderNet.addressOf("\"shown@other.example\" <real@lamps.example>"));
        assertEquals("", WiderNet.addressOf(null));
    }
}

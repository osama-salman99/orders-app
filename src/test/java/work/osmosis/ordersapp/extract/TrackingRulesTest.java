package work.osmosis.ordersapp.extract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TrackingRulesTest {

    @Test
    void theWordShippingIsNotTakenForAParcelKeyword() {
        // "verzending" holds "zending"; the number after it in a shop's subject is the order number.
        String text = "Uw bestelling - bevestiging van de verzending - 1234567890\n"
                + "Volg je pakket: Zending 2345678901";
        assertEquals("[2345678901]",
                TrackingRules.find(text, null, null).stream().map(TrackingNumber::number).toList().toString());
    }

    @Test
    void aParcelNumberListedBelowItsHeadingIsRead() {
        // DPD's layout: the heading, a blank line, then the number on its own line.
        String text = "Uw bestelling bevat pakketnummer(s):\n\n34567890123456\n\nVolg uw pakket";
        assertEquals("34567890123456",
                TrackingRules.find(text, null, "DPD").iterator().next().number());
    }

    @Test
    void aHeadingWithNothingBelowItReadsNothing() {
        assertTrue(TrackingRules.find("Reference number(s):\n\nSmith, Jo - PS0084", null, null).isEmpty());
    }

    @Test
    void aYunExpressNumberIsRead() {
        var found = TrackingRules.find("Your order has shipped!\nTracking number: YT4567890123456789\n", null, null);
        assertEquals("YT4567890123456789", found.iterator().next().number());
        assertEquals("YunExpress", found.iterator().next().carrier());
    }
}

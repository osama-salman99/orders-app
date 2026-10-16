package work.osmosis.ordersapp.extract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class DateRulesTest {

    private static final LocalDate SENT = LocalDate.of(2026, 10, 14);

    @Test
    void readsADateOnTheLineAfterItsLabel() {
        // A furniture shop's confirmation prints the label on one line and the date on the next.
        String text = "Truck delivery\nDelivery date:\nThursday 12 March 2026 ,\n08:00 - 18:00\n";
        DeliveryEstimate found = DateRules.find(text, LocalDate.of(2026, 3, 5));
        assertNotNull(found);
        assertEquals(LocalDate.of(2026, 3, 12), found.from());
        assertEquals(LocalDate.of(2026, 3, 12), found.to());
    }

    @Test
    void stillReadsADateOnTheSameLine() {
        DeliveryEstimate found = DateRules.find("Scheduled Delivery Date: Monday, 13/07/2026", LocalDate.of(2026, 7, 10));
        assertNotNull(found);
        assertEquals(LocalDate.of(2026, 7, 13), found.from());
    }

    @Test
    void readsTheDeliveryDayUnderItsHeading() {
        // No colon after the heading; the date is the whole of the next line.
        DeliveryEstimate found = DateRules.find(
                "Your delivery day\ntomorrow, Saturday, July 18, 2026\n", LocalDate.of(2026, 7, 17));
        assertNotNull(found);
        assertEquals(LocalDate.of(2026, 7, 18), found.from());
    }

    @Test
    void readsAPickUpDate() {
        DeliveryEstimate found = DateRules.find(
                "Pick up your order from\ntomorrow, Saturday, October 17, 2026\n", LocalDate.of(2026, 10, 16));
        assertNotNull(found);
        assertEquals(LocalDate.of(2026, 10, 17), found.from());
        DeliveryEstimate split = DateRules.find("Pakket 1\nBeschikbaar vanaf 25-7-2026\n", LocalDate.of(2026, 7, 24));
        assertNotNull(split);
        assertEquals(LocalDate.of(2026, 7, 25), split.from());
    }

    @Test
    void readsAWeekdayWrittenBeforeTheVisit() {
        // Sent on a Sunday: "Dinsdag" is the coming Tuesday.
        DeliveryEstimate found = DateRules.find(
                "Dinsdag komen we bij je langs (JVGL12345678901234567890)\nWe komen dinsdag bij je langs",
                LocalDate.of(2025, 5, 18));
        assertNotNull(found);
        assertEquals(LocalDate.of(2025, 5, 20), found.from());
    }

    @Test
    void aLeadTimeInWorkingDaysBecomesAWindowThatSkipsTheWeekend() {
        // Sent on a Thursday: four to five working days is the next Wednesday to Thursday.
        DeliveryEstimate found = DateRules.find("De levertijd bedraagt 4 - 5 werkdagen.", LocalDate.of(2026, 11, 26));
        assertNotNull(found);
        assertEquals(LocalDate.of(2026, 12, 2), found.from());
        assertEquals(LocalDate.of(2026, 12, 3), found.to());
    }

    @Test
    void aDeliveryPromiseInBusinessDaysIsRead() {
        DeliveryEstimate found = DateRules.find("Your order will be delivered within 3-5 business days.", SENT);
        assertNotNull(found);
        assertEquals(LocalDate.of(2026, 10, 19), found.from());
        assertEquals(LocalDate.of(2026, 10, 21), found.to());
    }

    @Test
    void aReturnPeriodIsNotADeliveryTime() {
        assertEquals(null, DateRules.find("Je kunt je bestelling binnen 30 dagen gratis retourneren.", SENT));
    }

    @Test
    void aRealDateBeatsALeadTime() {
        DeliveryEstimate found = DateRules.find(
                "Levertijd: 3-5 werkdagen.\nVerwachte bezorgdatum: 20 oktober 2026", SENT);
        assertEquals(LocalDate.of(2026, 10, 20), found.from());
    }

    @Test
    void readsTheDeliveryTimeLine() {
        // The date sits in a calendar tile fused onto the label; the weekday after it names the day.
        String text = "Your order was successful!\n\n6 DECDelivery time Sunday between 07:30 and 17:00Delivery address\n";
        DeliveryEstimate found = DateRules.find(text, LocalDate.of(2026, 12, 3));
        assertNotNull(found);
        assertEquals(LocalDate.of(2026, 12, 6), found.from());
    }

    @Test
    void readsDhlsExpectedMomentUnderItsHeading() {
        // "Verwacht" alone is a label too, and used to swallow the heading without reaching the day.
        String text = "We komen vandaag langs\nWe staan vandaag voor de deur\nVerwacht bezorgmoment\n"
                + "donderdag 3 december\n tussen 08.00 - 18.00 uur\nBezorgadres\n";
        DeliveryEstimate found = DateRules.find(text, LocalDate.of(2026, 12, 3));
        assertNotNull(found);
        assertEquals(LocalDate.of(2026, 12, 3), found.from());
        assertEquals(LocalDate.of(2026, 12, 3), found.to());
    }
}

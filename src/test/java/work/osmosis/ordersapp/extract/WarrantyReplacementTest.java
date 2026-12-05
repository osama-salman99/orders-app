package work.osmosis.ordersapp.extract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * A replacement sent out under warranty, in the words one maker uses: three emails with no order
 * number, no price and no list of items, which name a case, an authorisation (RMA), a part and, once
 * it has shipped, a parcel. The numbers here are made up.
 */
class WarrantyReplacementTest {

    @org.junit.jupiter.api.BeforeEach
    void knownSenders() {
        ExampleSenders.use();
    }

    private static final String GRANTED_SUBJECT = "Acme Warranty Replacement Confirmation Email";
    private static final String GRANTED = """
            Hi Sam,

            Thank you for contacting us about getting a replacement for the product you purchased.
            We received your request and are working to expedite replacing it.

            Your Replacement Merchandise Authorization (RMA) number is 1234567890.

            Please check your order details for accurate processing:

            Case Number: 23456789

            Defective Product Description:
            CABLE,USB,C,2M,TEST CABLE,XY
            Part Number: TST062zy-XY
            Quantity: 1

            Replacement Product Description:
            CABLE,USB,C,2M,TEST CABLE,XY
            Part Number: TST062zy-XY
            Quantity: 1
            """;

    private static final String PROCESSED_SUBJECT = "Your replacement request has been processed Case # 23456789";
    private static final String PROCESSED = """
            Hello Sam,

            We would like to inform you that your replacement request has been processed with reference \
            number 23456789. Once shipped, allow 7-14 business days for you to receive the replacement unit.
            Once you receive it, simply follow the steps below.
            """;

    private static final String SHIPPED_SUBJECT = "Your Acme Warranty Replacement Has Shipped - 1234567890";
    private static final String SHIPPED = """
            Dear Sam

            Your replacement has shipped. You may track your package here:
            34567890123

            Please note that it takes about 24 hours for the tracking information to update.

            Replacement Merchandise Authorization number (RMA) is 1234567890
            Case Number:23456789

            Shipping Type:DHLC-Parcel-DHLENDUSER
            Replacement Product Description:CABLE,USB,C,2M,TEST CABLE,XY
            Part Number: TST062zy-XY
            Quantity: 1
            """;

    private static final Instant SENT = Instant.parse("2026-12-03T10:00:00Z");

    private static EmailFacts read(String subject, String body) {
        return new EmailExtractor().read(subject, "care@acme-electronics.example", "Acme", body, null, SENT);
    }

    @Test
    void theFirstEmailIsAnOrderNamedByItsCaseAndItsAuthorisation() {
        EmailFacts facts = read(GRANTED_SUBJECT, GRANTED);
        assertTrue(facts.order(), String.valueOf(facts.ignoredBecause()));
        assertEquals("Acme", facts.shopName());
        assertEquals(Set.of("1234567890", "23456789"), facts.orderNumbers());
        assertEquals("CABLE, USB, C, 2M, TEST CABLE, XY", facts.itemSummary());
        assertFalse(facts.stage().finished());
    }

    @Test
    void theSecondSaysItIsBeingPreparedAndHowLongItWillTake() {
        EmailFacts facts = read(PROCESSED_SUBJECT, PROCESSED);
        assertTrue(facts.order());
        assertEquals(Set.of("23456789"), facts.orderNumbers());
        assertEquals(Stage.PROCESSING, facts.stage());
        // Seven and fourteen working days after Thursday 3 December 2026.
        assertNotNull(facts.delivery());
        assertEquals(LocalDate.of(2026, 12, 14), facts.delivery().from());
        assertEquals(LocalDate.of(2026, 12, 23), facts.delivery().to());
    }

    @Test
    void theThirdNamesTheParcelAndWhoCarriesIt() {
        EmailFacts facts = read(SHIPPED_SUBJECT, SHIPPED);
        assertEquals(Stage.SHIPPED, facts.stage());
        assertEquals(Set.of(new TrackingNumber("DHL", "34567890123")), facts.tracking());
        // The same two references as the first email, and the parcel number is not a third.
        assertEquals(Set.of("1234567890", "23456789"), facts.orderNumbers());
        assertEquals("CABLE, USB, C, 2M, TEST CABLE, XY", facts.itemSummary());
    }

    @Test
    void theCarrierIsTheOneWhosePageTheNumberLinksTo() {
        // The words say DHL, but the number itself is a link to PPL's tracking page, and dhl.com
        // answers that no such parcel exists.
        String html = "<p>You may track your package here:<br><a href=\"https://www.ppl.cz/en/track-a-shipment?"
                + "shipmentId=34567890123\">34567890123</a></p><p>Shipping Type:DHLC-Parcel-DHLENDUSER</p>";
        EmailFacts facts = new EmailExtractor().read(SHIPPED_SUBJECT, "care@acme-electronics.example", "Acme", SHIPPED, html, SENT);
        TrackingNumber parcel = facts.tracking().iterator().next();
        assertEquals(new TrackingNumber("PPL", "34567890123"), parcel);
        assertEquals("https://www.ppl.cz/en/track-a-shipment?shipmentId=34567890123", parcel.trackingUrl());
    }

    @Test
    void aLinkThroughAClickCounterStillNamesTheCarrier() {
        String html = "<a href=\"https://click.shop.example/t?u=https%3A%2F%2Fwww.dhl.com%2Ftrack%3Fid%3D34567890123\">x</a>";
        assertEquals("DHL", TrackingRules.linkedCarrier(html, "34567890123"));
        // A number that only sits inside a longer one is not linked.
        assertEquals("", TrackingRules.linkedCarrier(html, "4567890123"));
        // Links to two different carriers say nothing.
        assertEquals("", TrackingRules.linkedCarrier(html
                + "<a href=\"https://www.ppl.cz/en/track-a-shipment?shipmentId=34567890123\">y</a>", "34567890123"));
    }

    @Test
    void aWarrantyReplacementIsAnOrderEvenWhenTheWordIsNeverUsed() {
        assertTrue(OrderClassifier.classify("care@gadgets.example", false, "Your warranty replacement is confirmed",
                "We will send you a new one.\nCase Number: 56789012\n", Set.of("56789012"), Set.of()).order());
    }

    @Test
    void aCarrierIsOnlyTakenFromALineThatNamesExactlyOne() {
        assertEquals("PostNL", TrackingRules.namedCarrier("Thanks!\nCarrier: PostNL\nBye"));
        assertEquals("", TrackingRules.namedCarrier("We ship with DHL or PostNL, whichever is faster."));
        assertEquals("", TrackingRules.namedCarrier("Shipping method: DHL or PostNL"));
        assertEquals("", TrackingRules.namedCarrier("Shipping method: standard"));
    }

    @Test
    void theWordsAroundRmaAreNotReadOutOfOtherWords() {
        // "normal", "format" and "pharmacy" all hold the letters r-m-a.
        assertEquals(Set.of(), OrderNumberRules.find("Your normal format 2026",
                "Pharma 12345678 in the normal format 87654321", Set.of()));
    }

    @Test
    void allowingDaysIsOnlyADeliveryTimeWhenReceivingIsSaid() {
        LocalDate sent = LocalDate.of(2026, 12, 3);
        assertNull(DateRules.find("Please allow 5 business days for your refund to show.", sent));
        assertNotNull(DateRules.find("Please allow 2 business days for delivery.", sent));
    }
}

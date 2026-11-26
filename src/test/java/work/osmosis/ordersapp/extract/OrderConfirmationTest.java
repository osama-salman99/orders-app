package work.osmosis.ordersapp.extract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** A shop's first email about an order: what it says has happened, not what it promises next. */
class OrderConfirmationTest {

    @org.junit.jupiter.api.BeforeEach
    void knownSenders() {
        ExampleSenders.use();
    }

    // The opening of a clothing shop's order confirmation, in the formal Dutch such shops write.
    private static final String CANDA_SUBJECT = "Uw bestelling - bevestiging van ontvangst 1234567890";
    private static final String CANDA_BODY = """
            Informatie voor uw aankopen op www.shop-fashion.example

            Beste klant,

            Hartelijk dank voor uw bestelling van 12 nov 2030 om 11:56 uur.

            De levertijd bedraagt 4 - 5 werkdagen.

            Zodra we uw bestelling hebben verzonden, ontvangt u van ons per e-mail een verzendbevestiging \
            met een trackinglink. Met deze trackinglink kunt u de status van uw bestelling in realtime volgen.

            Artikel overzicht
            Totaal 24,99 €

            Opdrachtnummer: 1234567890
            Klantnummer: 2345678901
            """;

    @Test
    void anOrderConfirmationIsOrderedEvenWhenItPromisesAShippingEmail() {
        assertEquals(Stage.ORDERED, StageRules.read(CANDA_SUBJECT, CANDA_BODY));
    }

    @Test
    void aPromiseInTheBodySaysNothingAboutWhereTheOrderIsNow() {
        String body = "Bedankt! Zodra we uw bestelling hebben verzonden, ontvangt u een verzendbevestiging.";
        assertEquals(Stage.UNKNOWN, StageRules.read("Over uw aankoop", body));
        assertEquals(Stage.SHIPPED, StageRules.read("Over uw aankoop", "Uw bestelling is verzonden."));
    }

    @Test
    void theFormalThankYouCountsAsAnOrderConfirmation() {
        assertEquals(Stage.ORDERED, StageRules.read("Uw aankoop", "Hartelijk dank voor uw bestelling bij ons."));
    }

    @Test
    void aKnownShopIsNamedAndItsOrderNumberRead() {
        EmailFacts facts = new EmailExtractor().read(CANDA_SUBJECT, "service@mail.shop-fashion.example", null,
                CANDA_BODY, null, Instant.parse("2030-11-12T10:56:00Z"));
        assertEquals("Fashion & Co", facts.shopName());
        assertEquals(Set.of("1234567890"), facts.orderNumbers());
        assertEquals(Stage.ORDERED, facts.stage());
    }

    @Test
    void anAdvertisementForADeliveryServiceIsNotAnOrder() {
        EmailFacts facts = new EmailExtractor().read("New way of receiving parcels at home", "hello@parcelbox.example",
                "Parcelbox", "You'll get a notification in the app as soon as your parcel is delivered.", null,
                Instant.parse("2026-09-01T06:13:00Z"));
        assertFalse(facts.order());
    }

    @Test
    void aNoticeThatAProductCanNoLongerBeSentIsNotAnOrder() {
        EmailFacts facts = new EmailExtractor().read("STOLPA is no longer sold for delivery", "noreply@homestore.example",
                "Home Store", "Unfortunately, STOLPA stool is no longer being sold for delivery.\n"
                        + "Visit us at homestore.example or in store to shop for similar products.\n", null,
                Instant.parse("2026-10-07T20:00:00Z"));
        assertFalse(facts.order());
    }

    @Test
    void anOrderAtACafeTableIsDoneOnTheSpot() {
        Instant sent = Instant.parse("2026-10-10T10:07:00Z");
        EmailFacts facts = new EmailExtractor().read("Your order at Cafe Example", "no-reply@orderbilly.com", "Billy",
                "Hey Sam,\nThanks for ordering!\n| Product | Amount | Price |\n| Latte | 1 | €3.8 |\nCheers, Team Cafe Example\n",
                null, sent);
        assertEquals(true, facts.order());
        assertEquals(Stage.DELIVERED, facts.stage());
        assertEquals("Cafe Example", facts.shopName());
        assertEquals(java.time.LocalDate.of(2026, 10, 10), facts.delivery().from());
        // The same words from a shop that sends parcels say nothing about arrival.
        EmailFacts shop = new EmailExtractor().read("Your order at Cafe Example", "no-reply@example-shop.nl", "Shop",
                "Thanks for ordering!\n", null, sent);
        assertEquals(Stage.UNKNOWN, shop.stage());
    }
}

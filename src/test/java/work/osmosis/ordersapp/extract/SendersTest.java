package work.osmosis.ordersapp.extract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class SendersTest {

    @org.junit.jupiter.api.BeforeEach
    void knownSenders() {
        ExampleSenders.use();
    }

    @Test
    void aShippingServiceSendingForAShopIsNamedAfterTheShop() {
        Senders.Sender sender = Senders.identify("no-reply@myparcel.nl", "Plantshop.example");
        assertEquals("Plantshop", sender.name());
        // The same identity the shop's own mail would get.
        assertEquals(Senders.identify("info@plantshop.example").key(), sender.key());
    }

    @Test
    void aShopNameThatIsNotAnAddressIsKeptAsWritten() {
        assertEquals("Bakker Jansen", Senders.identify("no-reply@myparcel.nl", "Bakker Jansen").name());
    }

    @Test
    void theTwoWaysAShopWritesItsNameCompareEqual() {
        assertTrue(Senders.sendsForShops("no-reply@sendcloud.com"));
        assertFalse(Senders.sendsForShops("no-reply@m.examplegadgets.example"));
        assertEquals(Senders.compact("Examplegadgets"), Senders.compact("Example Gadgets"));
    }

    @Test
    void aReviewRequestQuotingAnOrderNumberIsNotAnOrder() {
        String subject = "Je feedback over bestelling ABC #1234-1234567 van Examplegadgets";
        assertFalse(OrderClassifier.classify("info@webwinkelkeur.nl", false, subject, "",
                java.util.Set.of("7375-1234567"), java.util.Set.of()).order());
        // The wording alone is enough, whoever sends it.
        assertFalse(OrderClassifier.classify("info@reviews.example.nl", false, subject, "",
                java.util.Set.of("7375-1234567"), java.util.Set.of()).order());
    }

    @Test
    void aKnownShopWritingThroughSendcloudUnderItsOwnSpellingIsThatShop() {
        assertEquals(Senders.identify("info@cornershop.example").key(),
                Senders.identify("noreply@sendcloud.com", "CornerShopStore").key());
    }

    @Test
    void aKnownShopOnShopifyIsThatShop() {
        Senders.Sender sender = Senders.identify("store+23456789@t.shopifyemail.com", "Board Games Store");
        assertEquals(Senders.identify("support@boardgames.example").key(), sender.key());
        assertEquals("Board Games", sender.name());
    }

    @Test
    void anUnknownShopOnShopifyKeepsItsOwnName() {
        Senders.Sender sender = Senders.identify("store+12345678@t.shopifyemail.com", "Puzzle Corner");
        assertEquals("shopify-12345678", sender.key());
        assertEquals("Puzzle Corner", sender.name());
    }

    @Test
    void anUnknownShopIsShownWithTheSpellingItSignsItsMailWith() {
        Senders.Sender sender = Senders.identify("info@thecornerpharmacy.example", "The Corner Pharmacy");
        assertEquals("The Corner Pharmacy", sender.name());
        // The identity stays the address, so earlier mail signed differently still joins.
        assertEquals("thecornerpharmacy.example", sender.key());
        // A From name that is not the address in words, or is in capitals only, changes nothing.
        assertEquals("Fizzbottle", Senders.identify("hello@fizzbottle.example", "Team Fizzbottle").name());
        assertEquals("Thecornerpharmacy", Senders.identify("info@thecornerpharmacy.example", "THE CORNER PHARMACY").name());
    }

    @Test
    @Timeout(value = 2, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aSubjectFullOfSpacesIsReadAtOnce() {
        // Anyone can send mail with "order" in its subject. A long run of spaces used to keep the
        // subject check busy for minutes, holding up every other order mail behind it.
        assertEquals(null, Senders.placeNamedInSubject("your order at" + " ".repeat(3000) + "!x"));
        assertEquals("Cafe Example", Senders.placeNamedInSubject("Your order at   Cafe Example !"));
        assertEquals("Cafe de Hoek", Senders.placeNamedInSubject("Je bestelling bij Cafe  de Hoek."));
    }
}

package work.osmosis.ordersapp.extract;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class StageRulesTest {

    @Test
    void aParcelLeftAtAPickupPointIsNotDelivered() {
        // PostNL's subject says "Afgeleverd" either way; only the body says it is still to collect.
        String body = "Hoi, je pakket van Gadgets ligt klaar bij het PostNL-punt "
                + "We bewaren je pakket t/m donderdag 22 oktober bij het PostNL-punt.";
        assertEquals(Stage.READY_FOR_PICKUP, StageRules.read("Afgeleverd: je pakket van Gadgets", body));
    }

    @Test
    void aParcelDeliveredHomeIsStillDelivered() {
        String body = "Hoi, je pakket van Gadgets is bezorgd. Bekijk de online versie.";
        assertEquals(Stage.DELIVERED, StageRules.read("Afgeleverd: je pakket van Gadgets", body));
    }

    @Test
    void aParcelThatArrivedAtTheCarrierIsOnItsWay() {
        assertEquals(Stage.SHIPPED, StageRules.read(
                "Update over je gadgets.example pakket: het is veilig aangekomen bij PostNL", ""));
    }

    @Test
    void aPackedOrderIsBeingPrepared() {
        assertEquals(Stage.PROCESSING, StageRules.read("Uw bestelling met nummer 12345678 is ingepakt",
                "We hebben uw bestelling ingepakt en klaargezet voor verzending.\nOntvangen & Betaald Ingepakt Verzonden\n"));
        assertEquals(Stage.SHIPPED, StageRules.read("Uw bestelling is ingepakt en verzonden", ""));
    }

    @Test
    void aPreorderShippingEstimateIsNotShipped() {
        assertEquals(Stage.PROCESSING, StageRules.read("Shipping update for Pocket Quest: the travel card game",
                "Preorder Shipping Update\nOrders placed after December 19 are expected to ship the first week of April.\n"));
        assertEquals(Stage.SHIPPED, StageRules.read("Shipping update for your order", "Your parcel is with the carrier.\n"));
    }

    @Test
    void theCarrierComingByTodayIsOutForDelivery() {
        // DHL's morning mail. The older wording "komen we bij je langs" has the words the other way round.
        assertEquals(Stage.OUT_FOR_DELIVERY, StageRules.read("We komen vandaag langs",
                "We staan vandaag voor de deur\nOnze bezorger staat vandaag op de stoep om zendingen af te leveren.\n"));
    }

    @Test
    void anOrderPickedInTheWarehouseIsBeingPrepared() {
        assertEquals(Stage.PROCESSING, StageRules.read("Sam, your IKEA order is picked",
                "Your IKEA order with order number 1234 is coming soon.\n"));
        // Picked up is the reader fetching it, which is not for this rule to call "being prepared".
        assertEquals(Stage.UNKNOWN, StageRules.read("Your order is picked up", ""));
        // Picked up by a carrier is the parcel leaving the shop.
        assertEquals(Stage.SHIPPED, StageRules.read("Your Gadgets order is on the move",
                "Your order has been picked up by Aramex. We'll continue to keep you updated.\n"));
        assertEquals(Stage.SHIPPED, StageRules.read("An update", "Your order has been picked up by Aramex.\n"));
    }

    @Test
    void anOrderCollectedByTheCarrierIsOnItsWay() {
        assertEquals(Stage.SHIPPED, StageRules.read("Sam, your IKEA order is collected",
                "Your IKEA order with order number 1234 is coming soon. "
                        + "Your order will be delivered by our carrier DHL to the following address:\n"));
        // Without a body saying it is still to come, "collected" may be the reader's own doing.
        assertEquals(Stage.UNKNOWN, StageRules.read("Your order is collected", "Thanks for visiting our store.\n"));
    }

    @Test
    void alterationsInProgressAreBeingPrepared() {
        assertEquals(Stage.PROCESSING, StageRules.read("Your alterations are in progress",
                "We're working on it\nAn expert tailor is crafting your perfect fit.\n"));
    }

    @Test
    void anInvoiceInTheFormalVoiceIsAnAcceptedOrder() {
        assertEquals(Stage.ORDERED, StageRules.read("Factuur voor uw bestelling 12345", ""));
    }

    @Test
    void aPurchaseAlreadyInHandIsDelivered() {
        // A till invoice: the subject reads as an invoice for an order, the body says it was bought in the shop.
        assertEquals(Stage.DELIVERED, StageRules.read("This is the invoice for your order 23456",
                "Hi,\nThank you for visiting our store in town. In the attachment, you can find the invoice "
                        + "(3456789) of your order with order number 23456.\nEnjoy your purchase!\n"));
        // Something extra bought from the delivery crew at the door.
        assertEquals(Stage.DELIVERED, StageRules.read("Finish your order 3456789",
                "Hi,\nYou purchased an extra product or service during the delivery of your order. The invoice "
                        + "can be found in the attachment. Pay the amount of € 19.99 within 14 days.\n"));
        // A VAT invoice for a delivery that has already happened, wrapped over two lines.
        assertEquals(Stage.DELIVERED, StageRules.read("Factuur van je bestelling!",
                "Beste klant,\nHierbij ontvangt u de BTW-factuur van de levering die in de afgelopen\n"
                        + "dagen heeft plaatsgevonden.\n"));
    }

    @Test
    void anInvoiceForAnOrderStillToComeStaysOrdered() {
        assertEquals(Stage.ORDERED, StageRules.read("This is the invoice for your order 45678",
                "Hi,\nIn the attachment, you can find the invoice of your order. We will let you know when it ships.\n"));
        // A shipping notice that mentions the shop is still on its way.
        assertEquals(Stage.SHIPPED, StageRules.read("Your order is on its way",
                "Thank you for visiting our store last week. Your order is on its way.\n"));
    }
}

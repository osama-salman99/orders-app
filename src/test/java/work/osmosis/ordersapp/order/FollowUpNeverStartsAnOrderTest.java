package work.osmosis.ordersapp.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import work.osmosis.ordersapp.domain.ReceivedEmail;
import work.osmosis.ordersapp.extract.Stage;

/**
 * A follow-up that names neither the order nor the parcel belongs to an order the shop has already
 * written about. On its own it would be an order nothing can ever finish, waiting beside the real one.
 */
class FollowUpNeverStartsAnOrderTest {

    private static final String SHOP = "gadgets.example";
    private static final Instant T = Instant.parse("2026-11-02T10:00:00Z");

    private final List<ReceivedEmail> mail = new ArrayList<>();

    private ReceivedEmail email(double day, Stage stage, String subject, String number, String parcel) {
        Instant sent = T.plus(Duration.ofMinutes(Math.round(day * 24 * 60)));
        ReceivedEmail email = new ReceivedEmail("<" + mail.size() + "@test>", subject, "Shop",
                "noreply@" + SHOP, sent, sent, null, "");
        ReflectionTestUtils.setField(email, "id", (long) mail.size() + 1);
        email.setExtracted(SHOP, "Gadgets", false, number, parcel == null ? null : "PostNL:" + parcel, null, null,
                null, null, null, stage);
        mail.add(email);
        return email;
    }

    /** Which order an email is in, as the place of that order in the list. */
    private int orderOf(ReceivedEmail email) {
        List<OrderGrouping.Group> groups = OrderGrouping.of(mail, Map.of());
        for (int i = 0; i < groups.size(); i++) {
            if (groups.get(i).emails().contains(email)) {
                return i;
            }
        }
        throw new AssertionError("in no order");
    }

    private void together(ReceivedEmail one, ReceivedEmail other) {
        assertEquals(orderOf(one), orderOf(other));
    }

    private void apart(ReceivedEmail one, ReceivedEmail other) {
        assertNotEquals(orderOf(one), orderOf(other));
    }

    @Test
    void anUpdateInWordsTheRulesCannotReadJoinsTheOrderUnderWay() {
        // An older order of the same shop is long delivered; the update is about the one on its way.
        ReceivedEmail older = email(-20, Stage.ORDERED, "Order received", "7001", null);
        email(-17, Stage.DELIVERED, "Order 7001 delivered", "7001", null);
        ReceivedEmail order = email(0, Stage.ORDERED, "Order received", "7002", null);
        ReceivedEmail update = email(3, Stage.UNKNOWN, "An update on your parcel", null, null);
        together(order, update);
        apart(older, update);
    }

    @Test
    void anUpdateAfterTheDeliveryJoinsTheOrderDelivered() {
        ReceivedEmail order = email(0, Stage.ORDERED, "Order received", "7003", null);
        email(3, Stage.DELIVERED, "Order 7003 delivered", "7003", null);
        together(order, email(5, Stage.UNKNOWN, "About your order", null, null));
        assertEquals(Stage.DELIVERED, OrderGrouping.stageFrom(OrderGrouping.of(mail, Map.of()).get(0).emails()));
    }

    @Test
    void aPreOrderMonthsOnItsWayTakesItsNews() {
        ReceivedEmail order = email(0, Stage.ORDERED, "Order received", "7004", null);
        together(order, email(58, Stage.SHIPPED, "It is on its way", null, null));
    }

    @Test
    void aDeliveredMailJoinsTheOnlyOrderUnderWay() {
        ReceivedEmail order = email(0, Stage.SHIPPED, "Order 7005 sent", "7005", null);
        together(order, email(2, Stage.DELIVERED, "Your order was delivered", null, null));
    }

    @Test
    void aDeliveredMailIsNotGuessedBetweenTwoOrders() {
        ReceivedEmail first = email(0, Stage.SHIPPED, "Order 7006 sent", "7006", null);
        ReceivedEmail second = email(1, Stage.SHIPPED, "Order 7007 sent", "7007", null);
        ReceivedEmail delivered = email(2, Stage.DELIVERED, "Your order was delivered", null, null);
        apart(first, delivered);
        apart(second, delivered);
    }

    @Test
    void aCancellationNeverLandsOnAnOrderThatHasLeftTheShop() {
        ReceivedEmail order = email(0, Stage.SHIPPED, "Order 7008 sent", "7008", null);
        apart(order, email(1, Stage.CANCELLED, "Your order was cancelled", null, null));
    }

    @Test
    void aParcelJoinsAnOrderConfirmedWithoutANumber() {
        ReceivedEmail order = email(0, Stage.ORDERED, "Your order is confirmed", null, null);
        together(order, email(8, Stage.SHIPPED, "Shipment status updated", null, "3SGADG10000001"));
    }

    @Test
    void aNumberFirstNamedWhenShippingJoinsTheOrderConfirmedWithoutOne() {
        ReceivedEmail order = email(0, Stage.ORDERED, "Your order is confirmed", null, null);
        together(order, email(2, Stage.PROCESSING, "Your parcel G7009 is packed", "G7009", null));
    }

    @Test
    void anInvoiceThatNamesNothingJoinsItsOrder() {
        ReceivedEmail order = email(0, Stage.ORDERED, "Order received", "7010", null);
        together(order, email(2, Stage.ORDERED, "The invoice for your order", null, null));
    }

    @Test
    void aTillReceiptIsAPurchaseOfItsOwn() {
        ReceivedEmail order = email(0, Stage.SHIPPED, "Order 7011 sent", "7011", null);
        apart(order, email(1, Stage.DELIVERED, "Je kassabon", null, null));
    }

    @Test
    void aSecondConfirmationIsAPurchaseOfItsOwn() {
        ReceivedEmail order = email(0, Stage.ORDERED, "Your order is confirmed", null, null);
        apart(order, email(1, Stage.ORDERED, "Your order is confirmed", null, null));
        apart(order, email(2, Stage.ORDERED, "Order received", "7012", null));
    }
}

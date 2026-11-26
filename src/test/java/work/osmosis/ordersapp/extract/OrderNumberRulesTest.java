package work.osmosis.ordersapp.extract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.junit.jupiter.api.Test;

class OrderNumberRulesTest {

    @Test
    void aReferenceThatNamesItsShopIsReadFromTheSubject() {
        // A shop whose confirmation and shipping emails carry this and no labelled number.
        assertEquals(Set.of("SHOPAB-12345"), OrderNumberRules.find("Your Order SHOPAB-12345", "", Set.of()));
        assertEquals(Set.of("SHOPAB-12345"),
                OrderNumberRules.find("A shipment for order SHOPAB-12345 is on the way", "", Set.of()));
    }

    @Test
    void ordinaryWordsAfterOrderAreNotAReference() {
        assertTrue(OrderNumberRules.find("Your order is on the way", "Order ID-card holder", Set.of()).isEmpty());
    }
}

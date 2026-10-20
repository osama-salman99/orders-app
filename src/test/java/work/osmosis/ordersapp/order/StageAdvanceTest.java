package work.osmosis.ordersapp.order;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import work.osmosis.ordersapp.extract.Stage;

class StageAdvanceTest {

    @Test
    void waitingAtAPickupPointAfterDeliveredTakesItBack() {
        // The shop and PostNL can both say "delivered" for a parcel dropped at a PostNL point, and
        // PostNL's next mail then says it is there to be collected.
        assertEquals(Stage.READY_FOR_PICKUP, OrderAssembler.advance(Stage.DELIVERED, Stage.READY_FOR_PICKUP));
    }

    @Test
    void anUpdateStillInFlightDoesNotUndoDelivery() {
        assertEquals(Stage.DELIVERED, OrderAssembler.advance(Stage.DELIVERED, Stage.SHIPPED));
        assertEquals(Stage.DELIVERED, OrderAssembler.advance(Stage.READY_FOR_PICKUP, Stage.DELIVERED));
    }
}

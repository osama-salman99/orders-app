package work.osmosis.ordersapp.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

/** The answers below have the shapes of PostNL's; the numbers and times are made up. */
class PostnlParcelTest {

    private final ObjectMapper json = new ObjectMapper();

    private CarrierParcel read(String parcel) {
        return PostnlParcel.read(json.readTree("{\"colli\":{\"3SABC123\":" + parcel + "}}"), "3SABC123");
    }

    @Test
    void readsAWholeDayAsADateWithoutATimeSlot() {
        CarrierParcel parcel = read("""
                {"eta":{"type":"WholeDay","start":"2025-10-18T00:00:00+02:00","end":"2025-10-18T23:59:59+02:00"},
                 "isDelivered":false,"statusPhase":{"index":2,"message":"Driver is en route to PostNL location"}}""");
        assertNotNull(parcel);
        assertEquals(LocalDate.of(2025, 10, 18), parcel.from());
        assertEquals(LocalDate.of(2025, 10, 18), parcel.to());
        assertNull(parcel.window());
        assertNull(parcel.deliveredAt());
        assertEquals("Driver is en route to PostNL location", parcel.note());
    }

    @Test
    void readsASpecificSlotAsATimeWindow() {
        CarrierParcel parcel = read("""
                {"eta":{"type":"Specific","start":"2025-09-16T11:25:00+02:00","end":"2025-09-16T13:25:00+02:00"},
                 "isDelivered":false}""");
        assertEquals("11:25–13:25", parcel.window());
    }

    @Test
    void readsDeliveryFromTheDeliveryDate() {
        CarrierParcel parcel = read("""
                {"eta":{"type":"WholeDay","start":"2025-09-19T00:00:00+02:00","end":"2025-09-19T23:59:59+02:00"},
                 "isDelivered":true,"deliveryDate":"2025-09-20T13:11:35+02:00",
                 "statusPhase":{"message":"Shipment collected at PostNL outlet"}}""");
        assertEquals(Instant.parse("2025-09-20T11:11:35Z"), parcel.deliveredAt());
        assertFalse(parcel.atPickupPoint());
    }

    @Test
    void notesAParcelWaitingAtAPickupPoint() {
        CarrierParcel parcel = read("""
                {"isDelivered":false,"isAtRetailLocation":true,"isPickedUpAtRetailLocation":false}""");
        assertTrue(parcel.atPickupPoint());
        assertNull(parcel.from());
    }

    @Test
    void aParcelDroppedAtAPickupPointIsNotDeliveredEvenWhenPostnlSaysSo() {
        CarrierParcel parcel = read("""
                {"isDelivered":true,"deliveryDate":"2025-10-21T15:34:30+02:00",
                 "isAtRetailLocation":true,"isPickedUpAtRetailLocation":false}""");
        assertNull(parcel.deliveredAt());
        assertTrue(parcel.atPickupPoint());
    }

    @Test
    void anUnknownBarcodeReadsAsNothing() {
        assertNull(PostnlParcel.read(json.readTree("{\"colli\":{}}"), "3SABC123"));
    }

    @Test
    void anOrderIsOnlyDeliveredOnceEveryParcelIs() {
        CarrierParcel arrived = new CarrierParcel(null, null, null, "Delivered", Instant.parse("2025-10-17T10:00:00Z"), false);
        CarrierParcel coming = new CarrierParcel(
                LocalDate.of(2025, 10, 19), LocalDate.of(2025, 10, 19), "14:00–16:00", "Sorted", null, false);
        CarrierParcel both = CarrierParcel.combine(List.of(arrived, coming));
        assertNull(both.deliveredAt());
        assertEquals(LocalDate.of(2025, 10, 19), both.from());
        assertEquals("14:00–16:00", both.window());

        CarrierParcel later = new CarrierParcel(null, null, null, "Delivered", Instant.parse("2025-10-19T13:00:00Z"), false);
        assertEquals(Instant.parse("2025-10-19T13:00:00Z"), CarrierParcel.combine(List.of(arrived, later)).deliveredAt());
    }
}

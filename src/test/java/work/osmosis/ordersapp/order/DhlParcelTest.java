package work.osmosis.ordersapp.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import work.osmosis.ordersapp.extract.TrackingNumber;

/**
 * The events below have the shapes of DHL's answers, for a parcel collected at a DHL point and for
 * one delivered to a shop's counter. The numbers and times are made up.
 */
class DhlParcelTest {

    private static final String ANNOUNCED = """
            {"category":"DATA_RECEIVED","status":"PRENOTIFICATION_RECEIVED","localTimestamp":"2025-11-14T09:22:37.736+01:00"}""";
    private static final String SORTED = """
            {"category":"UNDERWAY","status":"PARCEL_SORTED_AT_HUB","localTimestamp":"2025-11-15T13:47:01+01:00"}""";
    private static final String PLANNED = """
            {"category":"UNDERWAY","status":"DELIVERY_PLANNED_IN_ROUTE","localTimestamp":"2025-11-17T03:14:07+01:00",
             "momentIndication":"2025-11-17T14:30:00+01:00"}""";
    private static final String AT_DHL_POINT = """
            {"category":"IN_DELIVERY","status":"DELIVERED_AT_PARCELSHOP","localTimestamp":"2025-11-17T13:49:35+01:00"}""";
    private static final String TOLD_TO_COLLECT = """
            {"category":"IN_DELIVERY","status":"NOTIFICATION_FOR_PARCELSHOP_COLLECTION_HAS_BEEN_SENT",
             "localTimestamp":"2025-11-17T15:46:23.146+01:00","momentIndication":"2025-11-17T15:46:23.146+01:00"}""";
    private static final String COLLECTED = """
            {"category":"DELIVERED","status":"COLLECTED_AT_PARCELSHOP","localTimestamp":"2025-11-17T16:04:44.38+01:00",
             "momentIndication":"2025-11-17T16:04:44.38+01:00"}""";
    private static final String OUT_ALL_DAY = """
            {"category":"IN_DELIVERY","status":"OUT_FOR_DELIVERY","localTimestamp":"2025-12-04T09:34:00+01:00",
             "plannedDeliveryTimeframe":"2025-12-04T08:00:00+01:00/2025-12-04T18:00:00+01:00"}""";
    private static final String DELIVERED = """
            {"category":"DELIVERED","status":"DELIVERED","localTimestamp":"2025-12-04T17:14:25+01:00",
             "momentIndication":"2025-12-04T17:14:25+01:00"}""";

    private final ObjectMapper json = new ObjectMapper();

    private JsonNode answer(String deliveredAt, String... events) {
        String delivered = deliveredAt == null ? "" : "\"deliveredAt\":\"" + deliveredAt + "\",";
        return json.readTree("[{" + delivered + "\"isReturn\":false,\"events\":[" + String.join(",", events) + "]}]");
    }

    @Test
    void aPlannedMomentIsTheDayAndAnApproximateTime() {
        CarrierParcel parcel = DhlParcel.read(answer(null, ANNOUNCED, SORTED, PLANNED), true);
        assertNotNull(parcel);
        assertEquals(LocalDate.of(2025, 11, 17), parcel.from());
        assertEquals(LocalDate.of(2025, 11, 17), parcel.to());
        assertEquals("around 14:30", parcel.window());
        assertEquals("Planned for delivery", parcel.note());
        assertNull(parcel.deliveredAt());
        assertFalse(parcel.atPickupPoint());
    }

    @Test
    void aSlotOfTheWholeWorkingDayIsADayWithoutATime() {
        CarrierParcel parcel = DhlParcel.read(answer(null, ANNOUNCED, OUT_ALL_DAY), false);
        assertEquals(LocalDate.of(2025, 12, 4), parcel.from());
        assertNull(parcel.window());
        assertEquals("Out for delivery", parcel.note());
    }

    @Test
    void aShortSlotIsATimeWindow() {
        CarrierParcel parcel = DhlParcel.read(answer(null, """
                {"category":"IN_DELIVERY","status":"OUT_FOR_DELIVERY","localTimestamp":"2025-12-04T09:34:00+01:00",
                 "plannedDeliveryTimeframe":"2025-12-04T13:00:00+01:00/2025-12-04T15:00:00+01:00"}"""), true);
        assertEquals("13:00–15:00", parcel.window());
    }

    @Test
    void aParcelAnnouncedButNotHandedOverHasNoDayYet() {
        CarrierParcel parcel = DhlParcel.read(answer(null, ANNOUNCED), true);
        assertNull(parcel.from());
        assertEquals("Announced to DHL, not handed over yet", parcel.note());
    }

    @Test
    void aParcelLeftAtADhlPointIsWaitingNotDelivered() {
        CarrierParcel parcel = DhlParcel.read(answer(null, PLANNED, AT_DHL_POINT, TOLD_TO_COLLECT), true);
        assertTrue(parcel.atPickupPoint());
        assertNull(parcel.deliveredAt());
        assertNull(parcel.from());
        assertEquals("Waiting at the DHL point", parcel.note());
    }

    @Test
    void collectingItAtTheDhlPointIsDelivered() {
        CarrierParcel parcel = DhlParcel.read(
                answer("2025-11-17T16:04:44.38+01:00", PLANNED, AT_DHL_POINT, TOLD_TO_COLLECT, COLLECTED), false);
        assertEquals(Instant.parse("2025-11-17T15:04:44.380Z"), parcel.deliveredAt());
        assertFalse(parcel.atPickupPoint());
        assertEquals("Collected at the DHL point", parcel.note());
    }

    @Test
    void deliveredAtTheReadersOwnAddressIsDelivered() {
        CarrierParcel parcel = DhlParcel.read(answer("2025-12-04T17:14:25+01:00", OUT_ALL_DAY, DELIVERED), true);
        assertEquals(Instant.parse("2025-12-04T16:14:25Z"), parcel.deliveredAt());
        assertNull(parcel.elsewhereAt());
        assertEquals("Delivered", parcel.note());
    }

    /** The click-and-collect parcel: DHL delivered it to the shop, and the shop had yet to hand it over. */
    @Test
    void deliveredAtAnotherAddressDoesNotCloseTheOrder() {
        CarrierParcel parcel = DhlParcel.read(answer("2025-12-04T17:14:25+01:00", OUT_ALL_DAY, DELIVERED), false);
        assertNull(parcel.deliveredAt());
        assertFalse(parcel.atPickupPoint());
        assertNull(parcel.from());
        assertEquals(Instant.parse("2025-12-04T16:14:25Z"), parcel.elsewhereAt());
        assertEquals("Delivered, not at your address", parcel.note());
    }

    @Test
    void anAnswerWithoutAParcelAndAParcelGoingBackReadAsNothing() {
        assertNull(DhlParcel.read(json.readTree("[]"), true));
        assertNull(DhlParcel.read(json.readTree("[{\"isReturn\":true,\"events\":[" + DELIVERED + "]}]"), true));
    }

    @Test
    void askedWithThePostcodeFirstAndWithoutOnlyWhenDhlSaysNotFound() {
        JsonNode delivered = answer("2025-12-04T17:14:25+01:00", OUT_ALL_DAY, DELIVERED);
        List<String> asked = new ArrayList<>();

        // Addressed to the reader: the first answer is enough, and "delivered" counts.
        CarrierParcel here = DhlParcel.lookUp("JVGL01", "1234AB", key -> {
            asked.add(key);
            return new DhlParcel.Answer(200, delivered);
        });
        assertEquals(List.of("JVGL01+1234AB"), asked);
        assertNotNull(here.deliveredAt());

        // Not found with the postcode: asked again without, and "delivered" is somewhere else.
        asked.clear();
        Map<String, DhlParcel.Answer> answers = Map.of(
                "JVGL01+1234AB", new DhlParcel.Answer(404, null), "JVGL01", new DhlParcel.Answer(200, delivered));
        CarrierParcel elsewhere = DhlParcel.lookUp("JVGL01", "1234AB", key -> {
            asked.add(key);
            return answers.get(key);
        });
        assertEquals(List.of("JVGL01+1234AB", "JVGL01"), asked);
        assertNull(elsewhere.deliveredAt());
        assertNotNull(elsewhere.elsewhereAt());

        // No reply at all says nothing about the address, so nothing is concluded from it.
        asked.clear();
        assertNull(DhlParcel.lookUp("JVGL01", "1234AB", key -> {
            asked.add(key);
            return new DhlParcel.Answer(-1, null);
        }));
        assertEquals(List.of("JVGL01+1234AB"), asked);
    }

    @Test
    void onlyPostnlAndDutchDhlParcelNumbersAreAskedAbout() {
        assertTrue(CarrierTracking.canBeAskedAbout(new TrackingNumber("PostNL", "3SABC1234567")));
        assertTrue(CarrierTracking.canBeAskedAbout(new TrackingNumber("DHL", "JVGL0123456789012345")));
        assertFalse(CarrierTracking.canBeAskedAbout(new TrackingNumber("DHL", "1234567890")));
        assertFalse(CarrierTracking.canBeAskedAbout(new TrackingNumber("DPD", "01234567890123")));
    }

    @Test
    void anOrderWithAParcelDeliveredElsewhereStaysOpenUntilEveryParcelIsIn() {
        CarrierParcel elsewhere = DhlParcel.read(answer("2025-12-04T17:14:25+01:00", OUT_ALL_DAY, DELIVERED), false);
        CarrierParcel coming = DhlParcel.read(answer(null, ANNOUNCED, SORTED, PLANNED), true);
        CarrierParcel both = CarrierParcel.combine(List.of(elsewhere, coming));
        assertNull(both.deliveredAt());
        assertNull(both.elsewhereAt());
        assertEquals(LocalDate.of(2025, 11, 17), both.from());
    }
}

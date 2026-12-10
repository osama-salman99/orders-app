package work.osmosis.ordersapp.order;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import work.osmosis.ordersapp.extract.TrackingNumber;

/**
 * The events below have the shape of PPL's answer for a parcel sent from the Czech Republic and
 * handed to DHL here for delivery. The numbers and times are made up.
 */
class PplParcelTest {

    private static final String WAITING = """
            {"code":"WaitingForShipment","eventDate":"2025-12-05T16:51:14.6930000+01:00",
             "eventText":"We are waiting for the shipment to be accepted for transport"}""";
    private static final String PICKED_UP = """
            {"code":"ShipmentInTransport.TakeOverFromSender","eventDate":"2025-12-05T17:25:52.0000000+01:00",
             "eventText":"We have received the shipment from the sender"}""";
    private static final String HANDED_TO_DHL = """
            {"code":"HandedOverToForeignPartner","eventDate":"2025-12-08T17:31:49.0330000+01:00",
             "eventText":"The shipment has been handed over to a foreign partner for delivery"}""";
    private static final String OUT = """
            {"code":"Delivery","eventDate":"2025-12-10T09:35:06.0000000+01:00",
             "eventText":"The shipment is being delivered to the recipient at the destination"}""";
    private static final String DELIVERED = """
            {"code":"Delivered","eventDate":"2025-12-10T10:49:41.0000000+01:00",
             "eventText":"We have delivered the shipment to the recipient"}""";

    private final ObjectMapper json = new ObjectMapper();

    private JsonNode answer(String phase, String expected, String... events) {
        String day = expected == null ? "" : "\"expectedDeliveryDate\":\"" + expected + "\",";
        return json.readTree("{\"shipmentId\":\"12345678901\",\"phase\":\"" + phase + "\"," + day
                + "\"isBackToSender\":false,\"events\":[" + String.join(",", events) + "]}");
    }

    private String body(String phase, String... events) {
        return json.writeValueAsString(answer(phase, null, events));
    }

    @Test
    void aParcelPplDeliveredToThePostcodeItConfirmedIsDelivered() {
        CarrierParcel parcel = PplParcel.read(answer("Delivered", null, WAITING, PICKED_UP, HANDED_TO_DHL, OUT, DELIVERED), true);
        assertNotNull(parcel);
        assertEquals(Instant.parse("2025-12-10T09:49:41Z"), parcel.deliveredAt());
        assertEquals("Delivered", parcel.note());
        assertNull(parcel.elsewhereAt());
    }

    @Test
    void deliveredSomewhereElseNeverClosesTheOrder() {
        CarrierParcel parcel = PplParcel.read(answer("Delivered", null, WAITING, OUT, DELIVERED), false);
        assertNotNull(parcel);
        assertNull(parcel.deliveredAt());
        assertEquals(Instant.parse("2025-12-10T09:49:41Z"), parcel.elsewhereAt());
        assertEquals(DhlParcel.ELSEWHERE, parcel.note());
    }

    @Test
    void onTheWayItShowsWhereItIsAndTheDayPplExpects() {
        CarrierParcel parcel = PplParcel.read(
                answer("InTransport", "2025-12-10T00:00:00+01:00", WAITING, PICKED_UP, HANDED_TO_DHL), true);
        assertNotNull(parcel);
        assertNull(parcel.deliveredAt());
        assertEquals(LocalDate.of(2025, 12, 10), parcel.from());
        assertEquals(LocalDate.of(2025, 12, 10), parcel.to());
        assertEquals("Handed over to DHL for delivery here", parcel.note());
    }

    @Test
    void anUnknownStepShowsPplsOwnSentence() {
        String odd = """
                {"code":"SomethingNew","eventDate":"2025-12-09T10:00:00+01:00","eventText":"A new kind of step"}""";
        assertEquals("A new kind of step", PplParcel.read(answer("InTransport", null, WAITING, odd), true).note());
    }

    @Test
    void aParcelGoingBackToTheShopIsNotOneToWaitFor() {
        assertNull(PplParcel.read(answer("BackToSender", null, WAITING, PICKED_UP), true));
        assertNull(PplParcel.read(answer("Returning", null, WAITING, PICKED_UP), true));
    }

    @Test
    void theReadersPostcodeIsTriedFirstAndAWrongOneFallsBackToNone() {
        List<String> asked = new ArrayList<>();
        String delivered = body("Delivered", WAITING, DELIVERED);
        CarrierParcel here = PplParcel.lookUp("1000AA", zip -> {
            asked.add(zip);
            return new PplParcel.Answer(200, delivered);
        }, json::readTree);
        assertEquals(List.of("1000AA"), asked);
        assertNotNull(here.deliveredAt());

        asked.clear();
        CarrierParcel elsewhere = PplParcel.lookUp("1000AA", zip -> {
            asked.add(zip);
            return zip.isEmpty()
                    ? new PplParcel.Answer(200, delivered)
                    : new PplParcel.Answer(403, "\"Invalid ZIP code.\"");
        }, json::readTree);
        assertEquals(List.of("1000AA", ""), asked);
        assertNull(elsewhere.deliveredAt());
        assertNotNull(elsewhere.elsewhereAt());
    }

    @Test
    void anyOtherRefusalOrFailureLeavesTheOrderAsItWas() {
        List<String> asked = new ArrayList<>();
        assertNull(PplParcel.lookUp("1000AA", zip -> {
            asked.add(zip);
            return new PplParcel.Answer(403, "Forbidden");
        }, json::readTree));
        assertNull(PplParcel.lookUp("1000AA", zip -> {
            asked.add(zip);
            return new PplParcel.Answer(404, "");
        }, json::readTree));
        assertNull(PplParcel.lookUp("1000AA", zip -> {
            asked.add(zip);
            return new PplParcel.Answer(-1, null);
        }, json::readTree));
        assertEquals(List.of("1000AA", "1000AA", "1000AA"), asked);
    }

    @Test
    void pplParcelsAreAskedAbout() {
        assertTrue(CarrierTracking.canBeAskedAbout(new TrackingNumber("PPL", "12345678901")));
        assertFalse(CarrierTracking.canBeAskedAbout(new TrackingNumber("PPL", "")));
    }

    @Test
    void theAddressAndKeyAreReadFromPplsSettingsFile() {
        String file = "window.__CONFIG__ = {\"WIDGET_API_URL\": \"https://api.example.test/ppl/webapi/\","
                + " \"APIGEE_WIDGET_KEY\":\"made-up-key\"};";
        assertArrayEquals(new String[] {"https://api.example.test/ppl/webapi", "made-up-key"},
                CarrierTracking.pplSettings(file));
        assertNull(CarrierTracking.pplSettings("window.__CONFIG__ = {};"));
    }

    @Test
    void itKeepsEveryStepInPlainWordsOldestFirst() {
        CarrierParcel parcel = PplParcel.read(answer("Delivered", null, DELIVERED, OUT, HANDED_TO_DHL, PICKED_UP), true);
        assertNotNull(parcel);
        assertEquals(List.of(
                new CarrierParcel.Step(Instant.parse("2025-12-05T16:25:52Z"), "Picked up from the shop"),
                new CarrierParcel.Step(Instant.parse("2025-12-08T16:31:49.033Z"), "Handed over to DHL for delivery here"),
                new CarrierParcel.Step(Instant.parse("2025-12-10T08:35:06Z"), "Out for delivery"),
                new CarrierParcel.Step(Instant.parse("2025-12-10T09:49:41Z"), "Delivered")), parcel.steps());
    }

    @Test
    void aHandOverSomewhereElseIsSaidSoInTheSteps() {
        CarrierParcel parcel = PplParcel.read(answer("Delivered", null, OUT, DELIVERED), false);
        assertNotNull(parcel);
        assertEquals(DhlParcel.ELSEWHERE, parcel.steps().getLast().what());
    }

    @Test
    void aRepeatedStepIsSaidOnceAndTwoParcelsAreMergedByTime() {
        Instant t = Instant.parse("2025-12-10T08:00:00Z");
        CarrierParcel one = new CarrierParcel(null, null, null, null, null, false).withSteps(List.of(
                new CarrierParcel.Step(t, "Sorted"), new CarrierParcel.Step(t.plusSeconds(10), "Sorted"),
                new CarrierParcel.Step(t.plusSeconds(60), "Delivered")));
        CarrierParcel two = new CarrierParcel(null, null, null, null, null, false).withSteps(List.of(
                new CarrierParcel.Step(t.plusSeconds(30), "Out for delivery")));
        List<CarrierParcel.Step> merged = CarrierParcel.combine(List.of(one, two)).steps();
        assertEquals(List.of("Sorted", "Out for delivery", "Delivered"),
                merged.stream().map(CarrierParcel.Step::what).toList());
    }
}

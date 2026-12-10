package work.osmosis.ordersapp.order;

import java.time.Instant;
import work.osmosis.ordersapp.HomeZone;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import work.osmosis.ordersapp.HomeZone;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import work.osmosis.ordersapp.HomeZone;
import java.util.ArrayList;
import java.util.List;
import work.osmosis.ordersapp.HomeZone;
import java.util.Map;
import java.util.Set;
import work.osmosis.ordersapp.HomeZone;
import java.util.function.Function;
import tools.jackson.databind.JsonNode;
import work.osmosis.ordersapp.HomeZone;

/**
 * Reads what PPL, the Czech parcel company in DHL's group, says about one parcel. Shops in the Czech
 * Republic (a maker's warranty desk, say) send with PPL, and PPL hands the parcel to DHL here for the
 * last stretch, but its own tracking follows it to the door.
 *
 * <p>PPL's tracking is asked the way its own tracking page asks it: by parcel number, with a postcode.
 * PPL answers only when the postcode is the one the parcel is addressed to, and refuses with "Invalid
 * ZIP code." otherwise. That refusal is how a parcel addressed here is told from one that is not: as
 * with DHL, "delivered" only closes an order when PPL confirmed the reader's postcode.
 */
public final class PplParcel {


    /** PPL's phases for a parcel on its way back to the shop, or cancelled: nothing to wait for. */
    private static final Set<String> NOT_COMING = Set.of("Returning", "BackToSender", "Deleted");

    /** PPL's event codes, in the plain words the page shows. A code not listed shows PPL's own sentence. */
    private static final Map<String, String> IN_WORDS = Map.ofEntries(
            Map.entry("WaitingForShipment", "Announced to PPL, not handed over yet"),
            Map.entry("ShipmentInTransport.TakeOverFromSender", "Picked up from the shop"),
            Map.entry("ShipmentInTransport", "On its way"),
            Map.entry("HandedOverToForeignPartner", "Handed over to DHL for delivery here"),
            Map.entry("InputDepot.Foreign", "Sorted at a DHL centre here"),
            Map.entry("DeliveryDepot.Foreign", "At the local depot"),
            Map.entry("Delivery", "Out for delivery"),
            Map.entry("Delivered", "Delivered"));

    /** PPL's reply to one question: the HTTP status, or -1 when there was no reply, and its body. */
    public record Answer(int status, String body) {}

    private PplParcel() {}

    /**
     * Looks one parcel up: first with the reader's postcode, and only if PPL says that is not the
     * parcel's postcode, without one, so a parcel that went elsewhere still shows where it is.
     *
     * @param ask sends the question with the given postcode ("" for none) and returns PPL's reply
     * @param read turns a reply's body into JSON, or null when it is not JSON
     * @return the parcel, or null when PPL does not know it or could not be asked
     */
    public static CarrierParcel lookUp(
            String postcode, Function<String, Answer> ask, Function<String, JsonNode> read) {
        Answer here = ask.apply(postcode);
        if (here.status() == 200) {
            return read(read.apply(here.body()), true);
        }
        if (!wrongPostcode(here)) {
            return null;
        }
        Answer anywhere = ask.apply("");
        return anywhere.status() == 200 ? read(read.apply(anywhere.body()), false) : null;
    }

    /** Whether PPL refused because the postcode is not the parcel's, rather than for any other reason. */
    static boolean wrongPostcode(Answer answer) {
        return answer.status() == 403 && answer.body() != null && answer.body().contains("ZIP");
    }

    /**
     * Reads the parcel out of PPL's answer, or null when the answer describes none, or a parcel
     * going back to the shop.
     *
     * @param addressedHere whether PPL confirmed the parcel is addressed to the reader's postcode
     */
    public static CarrierParcel read(JsonNode parcel, boolean addressedHere) {
        if (parcel == null || !parcel.isObject() || parcel.path("events").isMissingNode()) {
            return null;
        }
        String phase = text(parcel.path("phase"));
        if (NOT_COMING.contains(phase) || parcel.path("isBackToSender").asBoolean(false)) {
            return null;
        }
        Instant delivered = null;
        String latestCode = "";
        String latestText = "";
        List<CarrierParcel.Step> steps = new ArrayList<>();
        for (JsonNode event : parcel.path("events")) {
            String code = text(event.path("code"));
            OffsetDateTime at = parse(text(event.path("eventDate")));
            String words = IN_WORDS.getOrDefault(code, text(event.path("eventText")));
            if (at != null && !words.isBlank()) {
                steps.add(new CarrierParcel.Step(at.toInstant(), words));
            }
            if ("Delivered".equals(code) && at != null) {
                delivered = at.toInstant();
            }
            if (!code.isBlank()) {
                latestCode = code;
                latestText = text(event.path("eventText"));
            }
        }
        String note = IN_WORDS.getOrDefault(latestCode, latestText.isBlank() ? null : latestText.strip());
        if (delivered != null) {
            return addressedHere
                    ? new CarrierParcel(null, null, null, note, delivered, false).withSteps(steps)
                    : new CarrierParcel(null, null, null, DhlParcel.ELSEWHERE, null, false, delivered)
                            .withSteps(CarrierParcel.handedOverElsewhere(steps, delivered));
        }
        if ("PickupPoint".equals(phase)) {
            return new CarrierParcel(null, null, null, "Waiting at the pickup point", null, true).withSteps(steps);
        }
        LocalDate day = null;
        OffsetDateTime expected = parse(text(parcel.path("expectedDeliveryDate")));
        if (expected != null) {
            day = expected.atZoneSameInstant(HomeZone.get()).toLocalDate();
        }
        return new CarrierParcel(day, day, null, note, null, false).withSteps(steps);
    }

    private static OffsetDateTime parse(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(value.trim());
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /** A field's text, or "" when it is absent or null — never the word "null". */
    private static String text(JsonNode node) {
        return node == null || node.isMissingNode() || node.isNull() ? "" : node.asText();
    }
}

package work.osmosis.ordersapp.order;

import java.time.Duration;
import work.osmosis.ordersapp.HomeZone;
import java.time.Instant;
import java.time.LocalDate;
import work.osmosis.ordersapp.HomeZone;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import work.osmosis.ordersapp.HomeZone;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import work.osmosis.ordersapp.HomeZone;
import java.util.ArrayList;
import java.util.List;
import work.osmosis.ordersapp.HomeZone;
import java.util.Locale;
import java.util.Map;
import work.osmosis.ordersapp.HomeZone;
import java.util.function.Function;
import tools.jackson.databind.JsonNode;
import work.osmosis.ordersapp.HomeZone;
import work.osmosis.ordersapp.extract.Stage;

/**
 * Reads what DHL's own tracking says about one parcel.
 *
 * <p>DHL describes a parcel as a list of events, oldest first, each with a status word. The day it
 * plans to come is not a field of its own: it rides along on the events that announce it, as one
 * moment ("around 14:30") or as a slot.
 *
 * <p><b>Whose "delivered" it is.</b> DHL says "delivered" the moment it hands the parcel to anyone
 * at the address on the label, and for a click-and-collect order that address is the shop's own
 * counter: the parcel then still has to be collected, and the shop writes when it can be. So
 * "delivered" is only taken as the reader having the parcel when DHL confirms the parcel was
 * addressed to the reader's own postcode, or when it was collected at a DHL point.
 */
public final class DhlParcel {

    /** What the page says when DHL handed the parcel over somewhere that is not the reader's address. */
    static final String ELSEWHERE = "Delivered, not at your address";

    /** The same hand-over, once the shop has written that the order waits to be collected. */
    static final String WHERE_YOU_COLLECT = "Delivered to the pickup place";

    /**
     * The carrier's note as the page should word it, given what stage the order is in.
     *
     * <p>"Delivered, not at your address" is a warning, and the right one while nobody has said where
     * the parcel went. Once the shop has written that the order is ready to be collected, that other
     * address is explained: it was the shop's counter or the pickup point, and the parcel is where it
     * should be. The warning then stood beside "Ready for pickup" and read as if something had gone
     * wrong with a parcel that was simply waiting.
     */
    public static String noteFor(String note, Stage stage) {
        return ELSEWHERE.equals(note) && stage == Stage.READY_FOR_PICKUP ? WHERE_YOU_COLLECT : note;
    }

    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");

    /** A slot longer than this is DHL saying "some time that day" (08:00 to 18:00), not a time to wait in for. */
    private static final Duration A_REAL_SLOT = Duration.ofHours(4);

    /** DHL's status words, in the plain words the page shows. A word not listed is shown as it is. */
    private static final Map<String, String> IN_WORDS = Map.ofEntries(
            Map.entry("PRENOTIFICATION_RECEIVED", "Announced to DHL, not handed over yet"),
            Map.entry("DATA_RECEIVED_WITH_PREFIX_LABEL", "Announced to DHL, not handed over yet"),
            Map.entry("PARCEL_SORTED_AT_HUB", "Sorted at a DHL centre"),
            Map.entry("DEPART_FACILITY", "Left the sorting centre"),
            Map.entry("ARRIVED_AT_DELIVERY_FACILITY", "At the local depot"),
            Map.entry("PARCEL_ARRIVED_AT_LOCAL_DEPOT", "At the local depot"),
            Map.entry("INFORMATION_ON_DELIVERY_TRANSMITTED", "Planned for delivery"),
            Map.entry("DELIVERY_PLANNED_IN_ROUTE", "Planned for delivery"),
            Map.entry("PARCEL_SCANNED_INTO_HAND-TERMINAL", "With the courier"),
            Map.entry("PARCEL_HANDED_OVER_TO_COURIER", "With the courier"),
            Map.entry("OUT_FOR_DELIVERY", "Out for delivery"),
            Map.entry("DELIVERED_AT_PARCELSHOP", "Waiting at the DHL point"),
            Map.entry("NOTIFICATION_FOR_PARCELSHOP_COLLECTION_HAS_BEEN_SENT", "Waiting at the DHL point"),
            Map.entry("COLLECTED_AT_PARCELSHOP", "Collected at the DHL point"),
            Map.entry("DELIVERED", "Delivered"));

    /** DHL's reply to one question: the HTTP status, or -1 when there was no reply, and what it said. */
    public record Answer(int status, JsonNode body) {}

    private DhlParcel() {}

    /**
     * Asks DHL about one parcel, and learns on the way whether it is addressed to the reader.
     *
     * <p>DHL answers to the barcode alone, but asked with a postcode it only answers when the parcel
     * is addressed there, and says "not found" otherwise. So it is asked with the reader's postcode
     * first, and only on a clear "not found" again without. Any other failure is no news for now:
     * guessing from it would call a parcel at the reader's own door "not at your address".
     *
     * @param ask sends one question — the barcode, or the barcode, a plus and the postcode
     */
    public static CarrierParcel lookUp(String barcode, String postcode, Function<String, Answer> ask) {
        Answer here = ask.apply(barcode + "+" + postcode);
        if (here.status() == 200) {
            return read(here.body(), true);
        }
        if (here.status() != 404) {
            return null;
        }
        Answer anywhere = ask.apply(barcode);
        return anywhere.status() == 200 ? read(anywhere.body(), false) : null;
    }

    /**
     * Reads the parcel out of DHL's answer, or null when the answer describes none, or describes a
     * parcel travelling back to a shop.
     *
     * @param addressedHere whether DHL confirmed the parcel is addressed to the reader's postcode
     */
    public static CarrierParcel read(JsonNode answer, boolean addressedHere) {
        JsonNode parcel = answer != null && answer.isArray() && !answer.isEmpty() ? answer.get(0) : null;
        if (parcel == null || !parcel.isObject() || parcel.path("isReturn").asBoolean(false)) {
            return null;
        }
        LocalDate from = null;
        LocalDate to = null;
        String window = null;
        boolean atDhlPoint = false;
        boolean collected = false;
        Instant handedOver = null;
        String latest = "";
        List<CarrierParcel.Step> steps = new ArrayList<>();
        for (JsonNode event : parcel.path("events")) {
            String status = text(event.path("status"));
            OffsetDateTime at = time(event.path("localTimestamp"));
            if (at == null) {
                at = time(event.path("timestamp"));
            }
            if (at != null && !status.isBlank()) {
                steps.add(new CarrierParcel.Step(at.toInstant(), inWords(status)));
            }
            String[] slot = text(event.path("plannedDeliveryTimeframe")).split("/");
            OffsetDateTime start = slot.length == 2 ? parse(slot[0]) : null;
            OffsetDateTime end = slot.length == 2 ? parse(slot[1]) : null;
            OffsetDateTime moment = time(event.path("momentIndication"));
            if (start != null && end != null) {
                from = dayOf(start);
                to = dayOf(end);
                window = Duration.between(start, end).compareTo(A_REAL_SLOT) <= 0 ? clock(start) + "–" + clock(end) : null;
            } else if (moment != null && at != null && moment.isAfter(at.plusMinutes(1))) {
                // A moment later than the event stating it is a plan. The same field on a "delivered"
                // event only repeats when that happened.
                from = dayOf(moment);
                to = from;
                window = "around " + clock(moment);
            }
            if ("DELIVERED_AT_PARCELSHOP".equals(status)) {
                atDhlPoint = true;
            }
            if ("COLLECTED_AT_PARCELSHOP".equals(status)) {
                collected = true;
            }
            if ("DELIVERED".equals(text(event.path("category"))) && at != null) {
                handedOver = at.toInstant();
            }
            if (!status.isBlank()) {
                latest = status;
            }
        }
        String note = latest.isBlank() ? null : inWords(latest);
        if (handedOver != null) {
            OffsetDateTime stated = time(parcel.path("deliveredAt"));
            Instant when = stated == null ? handedOver : stated.toInstant();
            if (collected || addressedHere) {
                return new CarrierParcel(null, null, null, note, when, false).withSteps(steps);
            }
            return new CarrierParcel(null, null, null, ELSEWHERE, null, false, when)
                    .withSteps(CarrierParcel.handedOverElsewhere(steps, handedOver));
        }
        if (atDhlPoint) {
            return new CarrierParcel(null, null, null, note, null, true).withSteps(steps);
        }
        return new CarrierParcel(from, to, window, note, null, false).withSteps(steps);
    }

    private static String inWords(String status) {
        String known = IN_WORDS.get(status);
        if (known != null) {
            return known;
        }
        String plain = status.replace('_', ' ').replace('-', ' ').toLowerCase(Locale.ROOT);
        return Character.toUpperCase(plain.charAt(0)) + plain.substring(1);
    }

    private static LocalDate dayOf(OffsetDateTime time) {
        return time.atZoneSameInstant(HomeZone.get()).toLocalDate();
    }

    private static String clock(OffsetDateTime time) {
        return time.atZoneSameInstant(HomeZone.get()).format(CLOCK);
    }

    private static OffsetDateTime time(JsonNode node) {
        return parse(text(node));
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

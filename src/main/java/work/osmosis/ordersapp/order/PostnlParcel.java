package work.osmosis.ordersapp.order;

import java.time.Instant;
import work.osmosis.ordersapp.HomeZone;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import work.osmosis.ordersapp.HomeZone;
import java.time.ZoneId;
import java.util.ArrayList;
import work.osmosis.ordersapp.HomeZone;
import java.util.List;
import java.time.format.DateTimeFormatter;
import work.osmosis.ordersapp.HomeZone;
import java.time.format.DateTimeParseException;
import tools.jackson.databind.JsonNode;
import work.osmosis.ordersapp.HomeZone;

/**
 * Reads what PostNL's own tracking says about one parcel.
 *
 * <p>PostNL's emails never carry the delivery day — the "we're bringing your parcel soon" mail only
 * links to its tracking page — but that page reads from a plain JSON address that answers to the
 * barcode and the delivery postcode. This is the reading of that answer.
 */
public final class PostnlParcel {

    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");

    private PostnlParcel() {}

    /**
     * Reads one parcel out of PostNL's answer, or null when the answer does not describe it — which
     * is what PostNL sends for a barcode it does not know or a postcode that does not match.
     */
    public static CarrierParcel read(JsonNode answer, String barcode) {
        JsonNode parcel = answer.path("colli").path(barcode);
        if (parcel.isMissingNode() || !parcel.isObject()) {
            return null;
        }
        OffsetDateTime start = time(parcel.path("eta").path("start"));
        OffsetDateTime end = time(parcel.path("eta").path("end"));
        LocalDate from = start == null ? null : start.atZoneSameInstant(HomeZone.get()).toLocalDate();
        LocalDate to = end == null ? from : end.atZoneSameInstant(HomeZone.get()).toLocalDate();
        // "WholeDay" runs from midnight to 23:59:59 and is not a time slot; only a "Specific" one is.
        String window = start != null && end != null && "Specific".equals(text(parcel.path("eta").path("type")))
                ? start.atZoneSameInstant(HomeZone.get()).format(CLOCK) + "–" + end.atZoneSameInstant(HomeZone.get()).format(CLOCK)
                : null;
        // Dropped at a pickup point and not yet collected is not delivered, even in the moment PostNL
        // briefly says it is: it can answer "delivered" for a parcel that has only reached the PostNL
        // point, and minutes later "to be collected at PostNL outlet".
        boolean waitingAtPickup = parcel.path("isAtRetailLocation").asBoolean(false)
                && !parcel.path("isPickedUpAtRetailLocation").asBoolean(false);
        Instant deliveredAt = null;
        if (parcel.path("isDelivered").asBoolean(false) && !waitingAtPickup) {
            OffsetDateTime when = time(parcel.path("deliveryDate"));
            if (when == null) {
                when = time(parcel.path("lastObservation"));
            }
            deliveredAt = when == null ? Instant.now() : when.toInstant();
        }
        String note = text(parcel.path("statusPhase").path("message"));
        List<CarrierParcel.Step> steps = new ArrayList<>();
        for (JsonNode seen : parcel.path("observations")) {
            OffsetDateTime at = time(seen.path("observationDate"));
            String what = text(seen.path("description"));
            if (at != null && !what.isBlank()) {
                steps.add(new CarrierParcel.Step(at.toInstant(), what));
            }
        }
        return new CarrierParcel(from, to, window, note.isBlank() ? null : note, deliveredAt, waitingAtPickup)
                .withSteps(steps);
    }

    private static OffsetDateTime time(JsonNode node) {
        String value = text(node);
        if (value.isBlank()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(value);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /** A field's text, or "" when it is absent or null — never the word "null". */
    private static String text(JsonNode node) {
        return node == null || node.isMissingNode() || node.isNull() ? "" : node.asText();
    }
}

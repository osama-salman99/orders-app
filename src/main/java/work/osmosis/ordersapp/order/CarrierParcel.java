package work.osmosis.ordersapp.order;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * What a carrier's own tracking says about one parcel, reduced to the parts the order page uses.
 * {@link PostnlParcel} and {@link DhlParcel} each read their carrier's answer into this one shape.
 *
 * @param from the first day it is expected, or null when the carrier has not said
 * @param to the last day it is expected; the same as {@code from} for a single day
 * @param window the promised time slot, as "11:25–13:25", or null while it is still the whole day
 * @param note one line on where the parcel is
 * @param deliveredAt when it was delivered to the reader or collected by them, or null until then
 * @param atPickupPoint whether it is waiting at a pickup point to be collected
 * @param elsewhereAt when the carrier handed it over at an address that is not the reader's — a
 *     shop's own counter for a click-and-collect order, say. That is the carrier's last word, but
 *     it is not the reader holding the parcel, so it never closes an order.
 * @param steps every step the carrier reported, oldest first, in the words the page shows
 */
public record CarrierParcel(
        LocalDate from,
        LocalDate to,
        String window,
        String note,
        Instant deliveredAt,
        boolean atPickupPoint,
        Instant elsewhereAt,
        List<Step> steps) {

    /** One step the carrier reported: when, and what happened, in plain words. */
    public record Step(Instant at, String what) {}

    public CarrierParcel {
        steps = steps == null ? List.of() : List.copyOf(steps);
    }

    public CarrierParcel(
            LocalDate from, LocalDate to, String window, String note, Instant deliveredAt, boolean atPickupPoint) {
        this(from, to, window, note, deliveredAt, atPickupPoint, null, List.of());
    }

    public CarrierParcel(
            LocalDate from, LocalDate to, String window, String note, Instant deliveredAt, boolean atPickupPoint,
            Instant elsewhereAt) {
        this(from, to, window, note, deliveredAt, atPickupPoint, elsewhereAt, List.of());
    }

    /**
     * The same parcel with the carrier's steps. A step saying the same as the one before it (a
     * carrier that sorts a parcel twice) is left out, and so is one without a time.
     */
    public CarrierParcel withSteps(List<Step> reported) {
        List<Step> inOrder = new ArrayList<>(reported.stream().filter(step -> step.at() != null).toList());
        inOrder.sort(Comparator.comparing(Step::at));   // PostNL lists them newest first
        List<Step> kept = new ArrayList<>();
        for (Step step : inOrder) {
            if (step.what() == null || step.what().isBlank()) {
                continue;
            }
            String what = step.what().strip();
            if (!kept.isEmpty() && kept.get(kept.size() - 1).what().equals(what)) {
                continue;
            }
            kept.add(new Step(step.at(), what));
        }
        return new CarrierParcel(from, to, window, note, deliveredAt, atPickupPoint, elsewhereAt, kept);
    }

    /**
     * Several parcels of one order, as one. The order is only delivered once every parcel is, and
     * until then it is the parcels still to come that decide when it is expected.
     */
    public static CarrierParcel combine(List<CarrierParcel> parcels) {
        if (parcels.size() == 1) {
            return parcels.get(0);
        }
        List<CarrierParcel> waiting = parcels.stream().filter(p -> p.deliveredAt() == null).toList();
        if (waiting.isEmpty()) {
            Instant last = parcels.stream().map(CarrierParcel::deliveredAt).max(Instant::compareTo).orElseThrow();
            return new CarrierParcel(null, null, null, parcels.get(parcels.size() - 1).note(), last, false, null,
                    allSteps(parcels));
        }
        LocalDate from = waiting.stream().map(CarrierParcel::from).filter(d -> d != null).min(LocalDate::compareTo).orElse(null);
        LocalDate to = waiting.stream().map(CarrierParcel::to).filter(d -> d != null).max(LocalDate::compareTo).orElse(null);
        // A time slot only means something when there is just one parcel left to wait in for.
        String window = waiting.size() == 1 ? waiting.get(0).window() : null;
        boolean allWaitingAtPickup = waiting.stream().allMatch(CarrierParcel::atPickupPoint);
        // The carrier has nothing more to say only when that is true of every parcel still open.
        Instant elsewhere = waiting.stream().allMatch(p -> p.elsewhereAt() != null)
                ? waiting.stream().map(CarrierParcel::elsewhereAt).max(Instant::compareTo).orElseThrow()
                : null;
        return new CarrierParcel(from, to, window, waiting.get(0).note(), null, allWaitingAtPickup, elsewhere,
                allSteps(parcels));
    }

    /** Every parcel's steps, as one list in the order they happened. */
    private static List<Step> allSteps(List<CarrierParcel> parcels) {
        List<Step> all = new ArrayList<>();
        parcels.forEach(p -> all.addAll(p.steps()));
        all.sort(Comparator.comparing(Step::at));
        return all;
    }

    /** The steps with the one at {@code handedOver} said as a hand-over somewhere else, not "Delivered". */
    static List<Step> handedOverElsewhere(List<Step> steps, Instant handedOver) {
        return steps.stream()
                .map(step -> step.at().equals(handedOver) ? new Step(step.at(), DhlParcel.ELSEWHERE) : step)
                .toList();
    }
}

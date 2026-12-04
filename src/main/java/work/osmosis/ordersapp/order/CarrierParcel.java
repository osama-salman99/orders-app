package work.osmosis.ordersapp.order;

import java.time.Instant;
import java.time.LocalDate;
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
 */
public record CarrierParcel(
        LocalDate from,
        LocalDate to,
        String window,
        String note,
        Instant deliveredAt,
        boolean atPickupPoint,
        Instant elsewhereAt) {

    public CarrierParcel(
            LocalDate from, LocalDate to, String window, String note, Instant deliveredAt, boolean atPickupPoint) {
        this(from, to, window, note, deliveredAt, atPickupPoint, null);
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
            return new CarrierParcel(null, null, null, parcels.get(parcels.size() - 1).note(), last, false);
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
        return new CarrierParcel(from, to, window, waiting.get(0).note(), null, allWaitingAtPickup, elsewhere);
    }
}

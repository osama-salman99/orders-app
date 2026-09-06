package work.osmosis.ordersapp.extract;

/**
 * A parcel's tracking number together with the carrier it belongs to.
 *
 * <p>The number alone is the useful part — it is what lets a carrier's email be recognised as being
 * about the same parcel as the shop's — but carrying the carrier with it means the detail page can
 * offer a link to the right tracking site.
 */
public record TrackingNumber(String carrier, String number) implements Comparable<TrackingNumber> {

    public TrackingNumber {
        number = number == null ? "" : number.trim().toUpperCase();
        carrier = carrier == null ? "" : carrier;
    }

    /** Where a person can go to look this parcel up, or null when the carrier has no known page. */
    public String trackingUrl() {
        return switch (carrier) {
            case "PostNL" -> "https://jouw.postnl.nl/track-and-trace/" + number;
            case "DHL" -> "https://www.dhl.com/nl-nl/home/tracking.html?tracking-id=" + number;
            case "UPS" -> "https://www.ups.com/track?tracknum=" + number;
            case "DPD" -> "https://tracking.dpd.de/status/nl_NL/parcel/" + number;
            case "Aramex" -> "https://www.aramex.com/track/results?ShipmentNumber=" + number;
            default -> null;
        };
    }

    @Override
    public int compareTo(TrackingNumber other) {
        return number.compareTo(other.number);
    }
}

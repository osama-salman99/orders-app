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
        return trackingUrl(null);
    }

    /**
     * The same, for someone whose delivery postcode is known.
     *
     * <p>PostNL will not show a parcel from its barcode alone — its page answers "the opened link
     * does not contain a (valid) postal code" and makes you type one in. The postcode goes in the
     * address itself, as {@code <barcode>-<country>-<postcode>}. DHL eCommerce takes it too, and
     * shows more with it. The other carriers are happy with the number on its own, so the postcode
     * is ignored for them.
     *
     * @param postcode the delivery postcode, spaces and case not important; null or blank is fine
     *                 and simply gives the plain link back
     */
    public String trackingUrl(String postcode) {
        String tidy = postcode == null ? "" : postcode.replaceAll("\\s+", "").toUpperCase();
        return switch (carrier) {
            case "PostNL" -> tidy.isEmpty()
                    ? "https://jouw.postnl.nl/track-and-trace/" + number
                    : "https://jouw.postnl.nl/track-and-trace/" + number + "-NL-" + tidy;
            // A JVGL number is DHL eCommerce Netherlands, whose app on the phone answers only for
            // its own address: this is the link DHL's own emails use, so a tap opens the DHL app
            // when it is installed and DHL's page when it is not. dhl.com is not one the app takes.
            case "DHL" -> number.startsWith("JVGL")
                    ? "https://my.dhlecommerce.nl/go-track-trace?pid=" + number + "&lang=en_NL"
                            + (tidy.isEmpty() ? "" : "&pc=" + tidy)
                    : "https://www.dhl.com/nl-nl/home/tracking.html?tracking-id=" + number;
            case "UPS" -> "https://www.ups.com/track?tracknum=" + number;
            case "DPD" -> "https://tracking.dpd.de/status/nl_NL/parcel/" + number;
            case "Aramex" -> "https://www.aramex.com/track/results?ShipmentNumber=" + number;
            case "YunExpress" -> "https://www.yuntrack.com/parcelTracking?id=" + number;
            // PPL, the Czech parcel company in DHL's group: a parcel it carries is not on dhl.com.
            case "PPL" -> "https://www.ppl.cz/en/track-a-shipment?shipmentId=" + number;
            default -> null;
        };
    }

    @Override
    public int compareTo(TrackingNumber other) {
        return number.compareTo(other.number);
    }
}

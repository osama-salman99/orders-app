package work.osmosis.ordersapp.extract;

import java.util.Map;
import java.util.Set;

/**
 * A made-up list of known senders, as the {@code known_sender} table would hold it, for the tests that
 * need the rules to know a shop by name.
 */
public final class ExampleSenders {

    public static final Map<String, String> SHOPS = Map.of(
            "acme-electronics.example", "Acme",
            "gadgets.example", "Gadgets",
            "shop-fashion.example", "Fashion & Co",
            "cornershop.example", "Corner Shop",
            "boardgames.example", "Board Games");

    public static final Map<String, String> CARRIERS = Map.of("parcelpost.example", "Parcel Post");

    public static final Set<String> NEVER_ORDERS = Set.of("rides.example");

    private ExampleSenders() {}

    /** Hands the made-up list to the rules, in place of whatever was there. */
    public static void use() {
        Senders.use(SHOPS, CARRIERS, NEVER_ORDERS);
    }
}

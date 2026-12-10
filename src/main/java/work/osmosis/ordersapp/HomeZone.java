package work.osmosis.ordersapp;

import java.time.ZoneId;

/**
 * The time zone the reader lives in: which day an email arrived on, what "today" is, and the clock
 * times of a delivery window are all read in it.
 *
 * <p>Set with the server setting {@code ORDERS_TIME_ZONE} (a zone name such as {@code Europe/Paris});
 * without it the server's own zone is used. A name Java does not know stops the service at start,
 * rather than showing every date a few hours off.
 */
public final class HomeZone {

    private static final ZoneId ZONE = from(System.getenv("ORDERS_TIME_ZONE"));

    private HomeZone() {}

    public static ZoneId get() {
        return ZONE;
    }

    static ZoneId from(String setting) {
        return setting == null || setting.isBlank() ? ZoneId.systemDefault() : ZoneId.of(setting.strip());
    }
}

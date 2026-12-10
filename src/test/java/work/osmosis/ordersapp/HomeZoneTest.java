package work.osmosis.ordersapp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.DateTimeException;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

/** The time zone is a server setting, with the server's own zone when it is not set. */
class HomeZoneTest {

    @Test
    void theSettingNamesTheZone() {
        assertEquals(ZoneId.of("Europe/Paris"), HomeZone.from(" Europe/Paris "));
        assertEquals(ZoneId.of("America/New_York"), HomeZone.from("America/New_York"));
    }

    @Test
    void withoutTheSettingTheServersZoneIsUsed() {
        assertEquals(ZoneId.systemDefault(), HomeZone.from(null));
        assertEquals(ZoneId.systemDefault(), HomeZone.from(""));
    }

    @Test
    void anUnknownZoneIsRefused() {
        assertThrows(DateTimeException.class, () -> HomeZone.from("Mars/Olympus"));
    }

    @Test
    void theTestsRunInTheZoneTheBuildSets() {
        assertEquals(ZoneId.of("CET"), HomeZone.get());
    }
}

package work.osmosis.ordersapp;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * The order list narrows as you type, so the keyboard's search key has nothing left to do: it must put the
 * keyboard away and leave the orders found in view, not sit there doing nothing with the keyboard still up.
 */
class SearchKeyHidesKeyboardTest {

    @Test
    void theSearchKeySaysSearchAndLetsTheKeyboardGo() throws Exception {
        String page = Files.readString(Path.of("src/main/resources/static/index.html"));
        assertTrue(page.contains("<input id=\"filter\" type=\"search\" placeholder=\"Search orders\" autocomplete=\"off\" enterkeyhint=\"search\""),
                "the search field's key should read Search");
        assertTrue(page.contains("document.getElementById('filter').addEventListener('keydown'")
                && page.contains("if (e.key === 'Enter') { e.preventDefault(); input.blur(); return; }"),
                "the search key should put the keyboard away");
    }
}

package work.osmosis.ordersapp;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import eu.osmosis.auth.core.SsoCookie;
import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import work.osmosis.ordersapp.domain.OrderRepository;

/**
 * The page may be kept in the browser's back/forward cache (no-cache: still checked with the server),
 * so coming back from a tracking link shows the timeline where it was left. Its stylesheet is kept by the
 * phone only when asked for with the release in its address; without it, and the API, keep no-store.
 */
@SpringBootTest(properties = {"SSO_SIGNING_KEY=" + PageCacheTest.KEY, "management.server.port=0",
        "spring.datasource.url=jdbc:h2:mem:orders-cache-test", "spring.datasource.username=sa",
        "spring.datasource.password=", "orders.ingest-token=cache-test-ingest",
        "orders.archive-dir=build/test-data/cache/archive", "orders.image-dir=build/test-data/cache/images",
        "orders.marks-file=build/test-data/cache/reader-marks.json"})
@AutoConfigureMockMvc
class PageCacheTest {

    static final String KEY = "cache-test-key";
    static final FakeAuthServer AUTH = FakeAuthServer.start();

    @DynamicPropertySource
    static void lookup(DynamicPropertyRegistry registry) {
        registry.add("osmosis.auth.lookup-url", AUTH::url);
    }

    @AfterAll
    static void stop() {
        AUTH.close();
    }

    @Autowired private MockMvc mvc;
    @Autowired private OrderRepository orders;

    @Test
    void thePageMayBeRestoredItsReleasedStylesheetKeptAndTheApiNeverStored() throws Exception {
        AUTH.grant("reader", "orders:view");
        Cookie reader = new Cookie(SsoCookie.NAME, TestCookies.v2(KEY, "reader", TestCookies.inAnHour()));
        long id = Wall.order(orders, "CACHE-1", LocalDate.of(2026, 11, 3));
        for (String page : new String[] {"/", "/orders/" + id}) {
            mvc.perform(get(page).cookie(reader).accept(MediaType.TEXT_HTML, MediaType.ALL))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", "private, no-cache"));
        }
        // With the release in the address, the page's stylesheet is kept by the phone (never by Cloudflare).
        mvc.perform(get("/app.css?v=v9").cookie(reader).accept(MediaType.ALL))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, max-age=31536000, immutable"));
        // The page asks for it that way.
        mvc.perform(get("/index.html").cookie(reader).accept(MediaType.TEXT_HTML))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("/app.css?v=")));
        for (String file : new String[] {"/app.css", "/app.css?v="}) {
            mvc.perform(get(file).cookie(reader).accept(MediaType.ALL))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")));
        }
        for (String read : new String[] {"/api/orders", "/api/orders/" + id, "/api/orders?v=v9"}) {
            mvc.perform(get(read).cookie(reader).accept(MediaType.APPLICATION_JSON))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")));
        }
    }

    /** Signed out, the page is the sign-in redirect, and the phone must never keep that. */
    @Test
    void theSignInRedirectForThePageIsNeverStored() throws Exception {
        for (String page : new String[] {"/", "/orders/12"}) {
            mvc.perform(get(page).accept(MediaType.TEXT_HTML, MediaType.ALL))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")));
        }
    }

    /** The tab's icon is asked for with the release in its address, and kept by the phone for a year. */
    @Test
    void theIconIsKeptWithTheReleaseInItsAddress() throws Exception {
        Cookie reader = new Cookie(SsoCookie.NAME, TestCookies.v2(KEY, "reader", TestCookies.inAnHour()));
        mvc.perform(get("/index.html").cookie(reader).accept(MediaType.TEXT_HTML))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("/favicon.svg?v=")));
        mvc.perform(get("/favicon.svg?v=v9").cookie(reader))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, max-age=31536000, immutable"));
    }

    /** The font's address carries its checksum, so the phone keeps it for a year instead of fetching 90 KB per open. */
    @Test
    void theFontIsKeptForAYear() throws Exception {
        Cookie reader = new Cookie(SsoCookie.NAME, TestCookies.v2(KEY, "reader", TestCookies.inAnHour()));
        mvc.perform(get("/index.html").cookie(reader).accept(MediaType.TEXT_HTML))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("/fonts/archivo-258a93fe.woff2")));
        mvc.perform(get("/fonts/archivo-258a93fe.woff2").cookie(reader))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("max-age=31536000")))
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("immutable")));
    }
}

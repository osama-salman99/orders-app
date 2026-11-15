package work.osmosis.ordersapp;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
 * so coming back from a tracking link shows the timeline where it was left. The API keeps no-store.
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
    void thePageMayBeRestoredButTheApiIsNeverStored() throws Exception {
        AUTH.grant("reader", "orders:view");
        Cookie reader = new Cookie(SsoCookie.NAME, TestCookies.v2(KEY, "reader", TestCookies.inAnHour()));
        long id = Wall.order(orders, "CACHE-1", LocalDate.of(2026, 11, 3));
        for (String page : new String[] {"/", "/orders/" + id}) {
            mvc.perform(get(page).cookie(reader).accept(MediaType.TEXT_HTML, MediaType.ALL))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", "no-cache"));
        }
        for (String read : new String[] {"/api/orders", "/api/orders/" + id}) {
            mvc.perform(get(read).cookie(reader).accept(MediaType.APPLICATION_JSON))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")));
        }
    }
}

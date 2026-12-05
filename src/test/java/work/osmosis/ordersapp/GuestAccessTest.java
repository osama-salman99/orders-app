package work.osmosis.ordersapp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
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
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import work.osmosis.ordersapp.domain.Order;
import work.osmosis.ordersapp.domain.OrderRepository;

/**
 * Signed-in people who are not the owner. A guest of the flat (only {@code notes:edit}) gets the
 * "no access" page or {@code {"error":"no access"}}, never the login and never an order. Someone with
 * {@code orders:view} reads everything and changes nothing; {@code orders:edit} is what marks an order.
 * Each test uses its own name, because the app remembers osmosis-auth's answer for 15 seconds.
 */
@SpringBootTest(properties = {"SSO_SIGNING_KEY=" + GuestAccessTest.KEY, "management.server.port=0",
        "spring.datasource.url=jdbc:h2:mem:orders-guest-test", "spring.datasource.username=sa",
        "spring.datasource.password=", "orders.ingest-token=guest-test-ingest",
        "orders.archive-dir=build/test-data/guest/archive", "orders.image-dir=build/test-data/guest/images",
        "orders.marks-file=build/test-data/guest/reader-marks.json"})
@AutoConfigureMockMvc
class GuestAccessTest {

    static final String KEY = "guest-test-key";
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

    private static Cookie user(String name) {
        return new Cookie(SsoCookie.NAME, TestCookies.v2(KEY, name, TestCookies.inAnHour()));
    }

    @Test
    void aGuestOfTheFlatGetsNoAccessNeverTheLoginAndNoOrders() throws Exception {
        AUTH.grant("guest", "notes:edit");
        long id = Wall.order(orders, "GUEST-1", LocalDate.of(2026, 11, 1));
        // What a browser sends when someone opens the address: HTML first, anything else after.
        for (String page : new String[] {"/", "/index.html", "/orders/" + id, "/order.html?id=" + id}) {
            String html = mvc.perform(get(page).cookie(user("guest")).accept(MediaType.TEXT_HTML, MediaType.ALL))
                    .andExpect(status().isForbidden())
                    .andExpect(header().doesNotExist("Location"))
                    .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                    .andReturn().getResponse().getContentAsString();
            assertThat(html).as(page).contains("<h1>Orders</h1>", "Ask the owner for access.", "Sign out")
                    .doesNotContain("GUEST-1");
        }
        for (String read : new String[] {"/api/orders", "/api/orders/" + id, "/api/orders/" + id + "/replacements",
                "/api/orders/" + id + "/image", "/api/csrf", "/osmosis/me"}) {
            mvc.perform(get(read).cookie(user("guest")).accept(MediaType.APPLICATION_JSON))
                    .andExpect(status().isForbidden())
                    .andExpect(header().doesNotExist("Location"))
                    .andExpect(content().json("{\"error\":\"no access\"}", JsonCompareMode.STRICT));
        }
        // A change without the page's token is refused like any other request of hers...
        mvc.perform(post("/api/orders/" + id + "/delivered").cookie(user("guest")).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist("Location"));
        // ...and so is every change carrying a valid token, borrowed from someone allowed to load the page.
        AUTH.grant("guest-friend", "orders:view");
        Wall.Csrf borrowed = Wall.csrf(mvc, user("guest-friend"));
        long other = Wall.order(orders, "GUEST-2", LocalDate.of(2026, 11, 5));
        for (MockHttpServletRequestBuilder change : Wall.everyChange(id, other)) {
            mvc.perform(borrowed.on(change).cookie(user("guest")).accept(MediaType.APPLICATION_JSON))
                    .andExpect(status().isForbidden())
                    .andExpect(header().doesNotExist("Location"))
                    .andExpect(content().json("{\"error\":\"no access\"}", JsonCompareMode.STRICT));
        }
        assertUntouched(id);
        assertThat(AUTH.hits("guest")).as("the guest's privileges were really asked for").isPositive();
    }

    @Test
    void someoneWhoCanViewReadsEverythingButChangesNothing() throws Exception {
        AUTH.grant("viewer", "orders:view");
        long id = Wall.order(orders, "VIEW-1", LocalDate.of(2026, 11, 2));
        long other = Wall.order(orders, "VIEW-2", LocalDate.of(2026, 11, 6));
        mvc.perform(get("/").cookie(user("viewer")).accept(MediaType.TEXT_HTML, MediaType.ALL)).andExpect(status().isOk());
        mvc.perform(get("/orders/" + id).cookie(user("viewer"))).andExpect(status().isOk()).andExpect(forwardedUrl("/index.html"));
        mvc.perform(get("/api/orders").cookie(user("viewer")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + id + ")].orderNumber").value("VIEW-1"));
        mvc.perform(get("/api/orders/" + id).cookie(user("viewer"))).andExpect(status().isOk());
        mvc.perform(get("/api/orders/" + id + "/replacements").cookie(user("viewer"))).andExpect(status().isOk());
        mvc.perform(get("/api/orders/" + id + "/image").cookie(user("viewer"))).andExpect(status().isNotFound());
        mvc.perform(get("/osmosis/me").cookie(user("viewer")).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"user\":\"viewer\",\"owner\":false,\"privileges\":[\"orders:view\"]}",
                        JsonCompareMode.STRICT));
        // The page still gets its token, so it loads normally; every change is then refused.
        Wall.Csrf csrf = Wall.csrf(mvc, user("viewer"));
        for (MockHttpServletRequestBuilder change : Wall.everyChange(id, other)) {
            mvc.perform(csrf.on(change).cookie(user("viewer")).accept(MediaType.APPLICATION_JSON))
                    .andExpect(status().isForbidden())
                    .andExpect(header().doesNotExist("Location"))
                    .andExpect(content().json("{\"error\":\"forbidden\"}", JsonCompareMode.STRICT));
        }
        assertUntouched(id);
    }

    @Test
    void someoneWhoCanEditMarksAnOrder() throws Exception {
        AUTH.grant("editor", "orders:view", "orders:edit");
        long id = Wall.order(orders, "EDIT-1", LocalDate.of(2026, 11, 3));
        Wall.Csrf csrf = Wall.csrf(mvc, user("editor"));
        mvc.perform(csrf.on(post("/api/orders/" + id + "/delivered")).cookie(user("editor")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id));
        assertThat(orders.findById(id).orElseThrow().getMarkedDeliveredAt()).isNotNull();
    }

    @Test
    void aSignedOutVisitorIsStillSentToTheLogin() throws Exception {
        long id = Wall.order(orders, "ANON-1", LocalDate.of(2026, 11, 4));
        for (String path : new String[] {"/", "/orders/" + id, "/api/orders", "/api/orders/" + id}) {
            mvc.perform(get(path).accept(MediaType.TEXT_HTML, MediaType.ALL))
                    .andExpect(status().isFound())
                    .andExpect(header().string("Location", org.hamcrest.Matchers.startsWith("https://auth.example.test/")));
        }
    }

    private void assertUntouched(long id) {
        Order order = orders.findById(id).orElseThrow();
        assertThat(order.getMarkedDeliveredAt()).isNull();
        assertThat(order.getMarkedNotDeliveredAt()).isNull();
        assertThat(order.getDismissedAt()).isNull();
        assertThat(order.getReplacedByOrderId()).isNull();
    }
}

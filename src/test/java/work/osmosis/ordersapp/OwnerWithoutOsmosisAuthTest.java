package work.osmosis.ordersapp;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import eu.osmosis.auth.core.SsoCookie;
import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import work.osmosis.ordersapp.domain.OrderRepository;

/**
 * The owner never depends on osmosis-auth: with the privilege lookup pointing at a port that refuses
 * every connection, the owner's cookie (the contract's own test vector) still opens the page, every read
 * and every change.
 */
@SpringBootTest(properties = {"SSO_SIGNING_KEY=" + OwnerWithoutOsmosisAuthTest.KEY, "management.server.port=0",
        "spring.datasource.url=jdbc:h2:mem:orders-owner-test", "spring.datasource.username=sa",
        "spring.datasource.password=", "orders.ingest-token=owner-test-ingest",
        "orders.archive-dir=build/test-data/owner/archive", "orders.image-dir=build/test-data/owner/images",
        "orders.marks-file=build/test-data/owner/reader-marks.json",
        "osmosis.auth.lookup-url=http://127.0.0.1:1/api/me"})
@AutoConfigureMockMvc
class OwnerWithoutOsmosisAuthTest {

    /** The contract's test key, owner {@code owner}, and its valid v1 cookie (expires in 2100). */
    static final String KEY = "test-signing-key-0123456789";
    static final String OWNER_VECTOR =
            "b3duZXI6NDEwMjQ0NDgwMDo0N2RlODcxNDA1MmFlN2VmMzgxMWQ1M2YwMWQ1ZmRmMWMyNGE1ZDc0MThjZjBmYmEzYWFjMTMyNjg5NjFjNzNh";

    @Autowired private MockMvc mvc;
    @Autowired private OrderRepository orders;

    private final Cookie owner = new Cookie(SsoCookie.NAME, OWNER_VECTOR);

    @Test
    void theOwnerReadsEverythingWithOsmosisAuthDown() throws Exception {
        long id = Wall.order(orders, "OWNER-1", LocalDate.of(2026, 11, 1));
        mvc.perform(get("/").cookie(owner).accept(MediaType.TEXT_HTML, MediaType.ALL))
                .andExpect(status().isOk())
                .andExpect(forwardedUrl("index.html"));
        mvc.perform(get("/index.html").cookie(owner).accept(MediaType.TEXT_HTML, MediaType.ALL))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("/api/orders")));
        mvc.perform(get("/orders/" + id).cookie(owner)).andExpect(status().isOk()).andExpect(forwardedUrl("/index.html"));
        mvc.perform(get("/api/orders").cookie(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + id + ")].orderNumber").value("OWNER-1"));
        mvc.perform(get("/api/orders/" + id).cookie(owner)).andExpect(status().isOk());
        mvc.perform(get("/api/orders/" + id + "/replacements").cookie(owner)).andExpect(status().isOk());
        // No picture saved for this one: the handler ran and said so, rather than the wall answering.
        mvc.perform(get("/api/orders/" + id + "/image").cookie(owner)).andExpect(status().isNotFound());
        mvc.perform(get("/osmosis/me").cookie(owner).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"user\":\"owner\",\"owner\":true,\"privileges\":[\"*\"]}",
                        JsonCompareMode.STRICT));
    }

    @Test
    void theOwnerCanStillChangeEverythingWithOsmosisAuthDown() throws Exception {
        long id = Wall.order(orders, "OWNER-2", LocalDate.of(2026, 11, 2));
        long later = Wall.order(orders, "OWNER-3", LocalDate.of(2026, 11, 3));
        Wall.Csrf csrf = Wall.csrf(mvc, owner);
        for (MockHttpServletRequestBuilder change : Wall.changes(id, later)) {
            mvc.perform(csrf.on(change).cookie(owner).accept(MediaType.APPLICATION_JSON))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.id").value(id));
        }
    }
}

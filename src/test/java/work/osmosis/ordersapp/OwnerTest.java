package work.osmosis.ordersapp;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import eu.osmosis.auth.core.SsoCookie;
import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import work.osmosis.ordersapp.domain.OrderRepository;

/**
 * The owner, as osmosis-auth vouches for the cookie (the contract's own test vector), opens the page, every
 * read and every change. A cookie that only claims to be the owner's, signed with any other key, is sent to
 * sign in: the app holds no key of its own and trusts only osmosis-auth's answer.
 */
class OwnerTest extends AsTheOwner {

    @Autowired private MockMvc mvc;
    @Autowired private OrderRepository orders;

    private final Cookie owner = new Cookie(SsoCookie.NAME, OWNER_VECTOR);

    @Test
    void theOwnerReadsEverything() throws Exception {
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
    void theOwnerCanChangeEverything() throws Exception {
        long id = Wall.order(orders, "OWNER-2", LocalDate.of(2026, 11, 2));
        long later = Wall.order(orders, "OWNER-3", LocalDate.of(2026, 11, 3));
        Wall.Csrf csrf = Wall.csrf(mvc, owner);
        for (MockHttpServletRequestBuilder change : Wall.changes(id, later)) {
            mvc.perform(csrf.on(change).cookie(owner).accept(MediaType.APPLICATION_JSON))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.id").value(id));
        }
    }

    @Test
    void aCookieSignedWithAnyOtherKeyIsSentToSignIn() throws Exception {
        Cookie forged = new Cookie(SsoCookie.NAME, TestCookies.v1("a-guessed-key", "owner", TestCookies.inAnHour()));
        mvc.perform(get("/api/orders").cookie(forged).accept(MediaType.TEXT_HTML))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", org.hamcrest.Matchers.startsWith("https://auth.example.test/")));
        mvc.perform(get("/osmosis/me").cookie(forged).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().is3xxRedirection());
    }
}

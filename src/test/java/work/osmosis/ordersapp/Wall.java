package work.osmosis.ordersapp;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import work.osmosis.ordersapp.domain.Order;
import work.osmosis.ordersapp.domain.OrderRepository;

/** What the wall tests share: a saved order to point at, the page's CSRF token, and every kind of change. */
final class Wall {

    private Wall() {}

    /** The token the page fetches before it changes anything, with the session it belongs to. */
    record Csrf(MockHttpSession session, String header, String token) {
        MockHttpServletRequestBuilder on(MockHttpServletRequestBuilder request) {
            return request.session(session).header(header, token);
        }
    }

    static Csrf csrf(MockMvc mvc, Cookie cookie) throws Exception {
        MvcResult r = mvc.perform(get("/api/csrf").cookie(cookie).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andReturn();
        String body = r.getResponse().getContentAsString();
        return new Csrf((MockHttpSession) r.getRequest().getSession(false),
                JsonPath.read(body, "$.headerName"), JsonPath.read(body, "$.token"));
    }

    static long order(OrderRepository orders, String number, LocalDate day) {
        Order order = new Order();
        order.setShopKey("example");
        order.setShopName("Example Shop");
        order.setOrderNumber(number);
        order.setTitle("A lamp");
        order.setSortDate(day);
        return orders.save(order).getId();
    }

    /** Every change the page can make to {@code id} (and the link from it to {@code other}), in an order that works. */
    static List<MockHttpServletRequestBuilder> changes(long id, long other) {
        return List.of(
                post("/api/orders/" + id + "/delivered"),
                delete("/api/orders/" + id + "/delivered"),
                post("/api/orders/" + id + "/not-delivered"),
                delete("/api/orders/" + id + "/not-delivered"),
                post("/api/orders/" + id + "/dismissed"),
                delete("/api/orders/" + id + "/dismissed"),
                post("/api/orders/" + id + "/replaced-by/" + other),
                delete("/api/orders/" + id + "/replaced-by"),
                post("/api/orders/" + id + "/is-order"),
                delete("/api/orders/" + id + "/is-order"));
    }

    /** The two changes that answer "not an order": refused like the rest, but with an answer of their own shape. */
    static List<MockHttpServletRequestBuilder> notAnOrder(long id) {
        return List.of(post("/api/orders/" + id + "/not-order"), delete("/api/not-order/1"));
    }

    /** Everything that must be refused to someone who may not change anything. */
    static List<MockHttpServletRequestBuilder> everyChange(long id, long other) {
        List<MockHttpServletRequestBuilder> all = new java.util.ArrayList<>(changes(id, other));
        all.addAll(notAnOrder(id));
        return all;
    }
}

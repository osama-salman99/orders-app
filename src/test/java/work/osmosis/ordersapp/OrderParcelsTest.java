package work.osmosis.ordersapp;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import eu.osmosis.auth.core.SsoCookie;
import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import work.osmosis.ordersapp.domain.Order;
import work.osmosis.ordersapp.domain.OrderRepository;
import work.osmosis.ordersapp.domain.ReceivedEmail;
import work.osmosis.ordersapp.domain.ReceivedEmailRepository;
import work.osmosis.ordersapp.extract.Stage;

/**
 * An order's parcels, gathered from all of its emails: the list and an order's own page must agree,
 * oldest email first, a number named with its carrier beating the same number named bare, and no
 * parcel borrowed from another order's emails.
 */
@SpringBootTest(properties = {"SSO_SIGNING_KEY=" + OrderParcelsTest.KEY, "management.server.port=0",
        "spring.datasource.url=jdbc:h2:mem:orders-parcels-test", "spring.datasource.username=sa",
        "spring.datasource.password=", "orders.ingest-token=parcels-test-ingest",
        "orders.archive-dir=build/test-data/parcels/archive", "orders.image-dir=build/test-data/parcels/images",
        "orders.marks-file=build/test-data/parcels/reader-marks.json"})
@AutoConfigureMockMvc
class OrderParcelsTest {

    static final String KEY = "parcels-test-key";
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
    @Autowired private ReceivedEmailRepository emails;

    private void email(long orderId, String messageId, Instant sent, String tracking) {
        ReceivedEmail email = new ReceivedEmail(messageId, "Subject", "Shop", "shop@example.com",
                sent, sent, null, "body");
        email.setExtracted("example", "Example Shop", false, null, tracking, null, null, null, null, null,
                Stage.SHIPPED);
        email.setOrderId(orderId);
        emails.save(email);
    }

    @Test
    void theListAndTheOrderPageGiveTheSameParcels() throws Exception {
        AUTH.grant("viewer", "orders:view");
        Cookie viewer = new Cookie(SsoCookie.NAME, TestCookies.v2(KEY, "viewer", TestCookies.inAnHour()));
        long first = Wall.order(orders, "PARCELS-1", LocalDate.of(2026, 11, 10));
        long second = Wall.order(orders, "PARCELS-2", LocalDate.of(2026, 11, 11));
        Instant t = Instant.parse("2026-11-01T10:00:00Z");
        // Saved newest first, so only the sending time can put them in order.
        email(first, "<c@test>", t.plusSeconds(7200), "DHL:JVGL999");
        email(first, "<b@test>", t.plusSeconds(3600), "PostNL:3SABC123 DHL:JVGL999");
        email(first, "<a@test>", t, ":3SABC123");
        email(first, "<n@test>", t.plusSeconds(60), null);
        email(second, "<d@test>", t, "DPD:01234567");

        String row = "$[?(@.id == " + first + ")]";
        mvc.perform(get("/api/orders").cookie(viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath(row + ".parcels[0].number").value("3SABC123"))
                .andExpect(jsonPath(row + ".parcels[0].carrier").value("PostNL"))
                .andExpect(jsonPath(row + ".parcels[1].number").value("JVGL999"))
                .andExpect(jsonPath(row + ".parcels[1].carrier").value("DHL"))
                .andExpect(jsonPath(row + ".parcels.length()").value(2))
                .andExpect(jsonPath("$[?(@.id == " + second + ")].parcels[0].number").value("01234567"))
                .andExpect(jsonPath("$[?(@.id == " + second + ")].parcels.length()").value(1));
        mvc.perform(get("/api/orders/" + first).cookie(viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.order.parcels[0].number").value("3SABC123"))
                .andExpect(jsonPath("$.order.parcels[0].carrier").value("PostNL"))
                .andExpect(jsonPath("$.order.parcels[1].carrier").value("DHL"))
                .andExpect(jsonPath("$.order.parcels.length()").value(2));
    }

    @Test
    void theCarriersStepsAreToldAmongTheEmailsByTime() throws Exception {
        AUTH.grant("viewer", "orders:view");
        Cookie viewer = new Cookie(SsoCookie.NAME, TestCookies.v2(KEY, "viewer", TestCookies.inAnHour()));
        long id = Wall.order(orders, "PARCELS-3", LocalDate.of(2026, 11, 12));
        Instant t = Instant.parse("2026-11-01T10:00:00Z");
        email(id, "<s@test>", t, "PostNL:3SXYZ987");
        Order order = orders.findById(id).orElseThrow();
        Instant delivered = t.plusSeconds(7200);
        order.setCarrierTracking(null, null, null, "Delivered", delivered, false, delivered);
        order.setCarrierSteps("[{\"at\":\"" + t.plusSeconds(3600) + "\",\"what\":\"Out for delivery\"},"
                + "{\"at\":\"" + delivered + "\",\"what\":\"Delivered\"}]");
        orders.save(order);

        mvc.perform(get("/api/orders/" + id).cookie(viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.emails.length()").value(3))
                .andExpect(jsonPath("$.emails[0].fromCarrier").value(false))
                .andExpect(jsonPath("$.emails[1].subject").value("Out for delivery"))
                .andExpect(jsonPath("$.emails[1].sender").value("PostNL"))
                .andExpect(jsonPath("$.emails[1].fromCarrier").value(true))
                .andExpect(jsonPath("$.emails[1].became").doesNotExist())
                .andExpect(jsonPath("$.emails[2].subject").value("Delivered"))
                .andExpect(jsonPath("$.emails[2].became").value("DELIVERED"));
    }

    @Test
    void anOrderTheReaderTickedOffSitsOnTheDayItArrivedNotItsEstimate() throws Exception {
        AUTH.grant("viewer", "orders:view");
        Cookie viewer = new Cookie(SsoCookie.NAME, TestCookies.v2(KEY, "viewer", TestCookies.inAnHour()));
        long id = Wall.order(orders, "PARCELS-4", LocalDate.of(2026, 12, 14));
        Order order = orders.findById(id).orElseThrow();
        order.setStage(Stage.SHIPPED);
        order.setExpectedFrom(LocalDate.of(2026, 12, 14));
        order.setMarkedDeliveredAt(Instant.parse("2026-12-09T15:10:00Z"));
        orders.save(order);

        mvc.perform(get("/api/orders").cookie(viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + id + ")].sortDate").value("2026-12-09"))
                .andExpect(jsonPath("$[?(@.id == " + id + ")].stage").value("DELIVERED"));
    }

    @Test
    void theListIsRankedByWhenEachOrderLastMoved() throws Exception {
        AUTH.grant("viewer", "orders:view");
        Cookie viewer = new Cookie(SsoCookie.NAME, TestCookies.v2(KEY, "viewer", TestCookies.inAnHour()));
        LocalDate today = LocalDate.now(work.osmosis.ordersapp.HomeZone.get());
        Instant now = Instant.now();
        // Due soonest of all, but its pickup was ticked off just now: the newest news, so last.
        long pickup = Wall.order(orders, "RANK-1", today);
        Order order = orders.findById(pickup).orElseThrow();
        order.setStage(Stage.READY_FOR_PICKUP);
        order.setDeliveryDateAssumed(true);
        order.setLastEmailAt(now.minus(java.time.Duration.ofDays(3)));
        order.setMarkedDeliveredAt(now);
        orders.save(order);
        // Due in three days, last heard of two days ago.
        long coming = Wall.order(orders, "RANK-2", today.plusDays(3));
        order = orders.findById(coming).orElseThrow();
        order.setStage(Stage.SHIPPED);
        order.setLastEmailAt(now.minus(java.time.Duration.ofDays(2)));
        orders.save(order);
        // Its last email is older still, but the carrier scanned it yesterday.
        long scanned = Wall.order(orders, "RANK-3", today.plusDays(5));
        order = orders.findById(scanned).orElseThrow();
        order.setStage(Stage.SHIPPED);
        order.setLastEmailAt(now.minus(java.time.Duration.ofDays(5)));
        order.setCarrierSteps("[{\"at\":\"" + now.minus(java.time.Duration.ofDays(1)) + "\",\"what\":\"Sorted\"}]");
        orders.save(order);
        // Ticked off years after its last email, in a tidy-up: the tick says nothing, it stays put.
        long tidied = Wall.order(orders, "RANK-4", LocalDate.of(2023, 11, 20));
        order = orders.findById(tidied).orElseThrow();
        order.setLastEmailAt(Instant.parse("2023-11-20T08:00:00Z"));
        order.setMarkedDeliveredAt(now);
        orders.save(order);

        String body = mvc.perform(get("/api/orders").cookie(viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + pickup + ")].sortDate").value(today.toString()))
                .andExpect(jsonPath("$[?(@.id == " + tidied + ")].sortDate").value("2023-11-20"))
                .andReturn().getResponse().getContentAsString();
        int[] at = java.util.stream.LongStream.of(tidied, coming, scanned, pickup)
                .mapToInt(id -> body.indexOf("\"id\":" + id + ","))
                .toArray();
        org.assertj.core.api.Assertions.assertThat(at).isSorted().doesNotContain(-1);
    }
}

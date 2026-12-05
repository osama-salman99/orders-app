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
import work.osmosis.ordersapp.extract.Stage;

/**
 * The carrier handing a parcel over at another address is a warning, until the shop has written
 * that the order is ready to be collected: then that address was the place to collect it from, and
 * the page says so instead of warning about a parcel that is where it should be.
 */
@SpringBootTest(properties = {"SSO_SIGNING_KEY=" + PickupNoteTest.KEY, "management.server.port=0",
        "spring.datasource.url=jdbc:h2:mem:orders-pickup-note-test", "spring.datasource.username=sa",
        "spring.datasource.password=", "orders.ingest-token=pickup-note-test-ingest",
        "orders.archive-dir=build/test-data/pickup-note/archive",
        "orders.image-dir=build/test-data/pickup-note/images",
        "orders.marks-file=build/test-data/pickup-note/reader-marks.json"})
@AutoConfigureMockMvc
class PickupNoteTest {

    static final String KEY = "pickup-note-test-key";
    static final FakeAuthServer AUTH = FakeAuthServer.start();
    private static final String ELSEWHERE = "Delivered, not at your address";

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

    /** An order in {@code stage} whose carrier said {@code note} at its last lookup. */
    private long order(String number, Stage stage, String note) {
        Order order = orders.findById(Wall.order(orders, number, LocalDate.of(2026, 11, 20))).orElseThrow();
        order.setStage(stage);
        order.setCarrierTracking(null, null, null, note, null, false, Instant.parse("2026-11-20T09:00:00Z"));
        return orders.save(order).getId();
    }

    @Test
    void anOrderReadyToCollectSaysWhereTheParcelIs() throws Exception {
        AUTH.grant("viewer", "orders:view");
        Cookie viewer = new Cookie(SsoCookie.NAME, TestCookies.v2(KEY, "viewer", TestCookies.inAnHour()));
        long waiting = order("NOTE-1", Stage.READY_FOR_PICKUP, ELSEWHERE);
        long underWay = order("NOTE-2", Stage.SHIPPED, ELSEWHERE);
        long sorted = order("NOTE-3", Stage.READY_FOR_PICKUP, "Sorted");

        mvc.perform(get("/api/orders").cookie(viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + waiting + ")].carrierNote").value("Delivered to the pickup place"))
                // Nobody has said it is to be collected: the warning stands.
                .andExpect(jsonPath("$[?(@.id == " + underWay + ")].carrierNote").value(ELSEWHERE))
                // Any other note is left as the carrier gave it.
                .andExpect(jsonPath("$[?(@.id == " + sorted + ")].carrierNote").value("Sorted"));
        mvc.perform(get("/api/orders/" + waiting).cookie(viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.order.carrierNote").value("Delivered to the pickup place"));
    }
}

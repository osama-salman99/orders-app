package work.osmosis.ordersapp.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import work.osmosis.ordersapp.domain.ReceivedEmail;
import work.osmosis.ordersapp.domain.ReceivedEmailRepository;

/**
 * A shop's numberless "Your order is on its way" belongs to the order of that shop still under way,
 * not next to it as a blank order of its own — unless that order has been over for a while.
 */
@SpringBootTest(properties = {"management.server.port=0",
        "spring.datasource.url=jdbc:h2:mem:orders-under-way-test", "spring.datasource.username=sa",
        "spring.datasource.password=", "orders.ingest-token=under-way-test-ingest",
        "orders.archive-dir=build/test-data/under-way/archive", "orders.image-dir=build/test-data/under-way/images",
        "orders.marks-file=build/test-data/under-way/reader-marks.json"})
class NewsJoinsOrderUnderWayTest {

    @Autowired private OrderAssembler assembler;
    @Autowired private ReceivedEmailRepository emails;

    private Long file(String sender, String subject, String body, Instant sent) {
        ReceivedEmail email = new ReceivedEmail("<" + subject.hashCode() + sent + "@test>", subject, "Shop",
                sender, sent, sent, null, body);
        Long id = emails.save(email).getId();
        assembler.process(id);
        Long orderId = emails.findById(id).orElseThrow().getOrderId();
        assertNotNull(orderId, "read as an order: " + subject);
        return orderId;
    }

    private Long confirmation(String sender, String number, Instant sent) {
        return file(sender, "Order #" + number + " confirmed",
                "Thank you for your purchase!\nOrder #" + number + "\nTotal: € 59,90\n", sent);
    }

    private Long onItsWay(String sender, Instant sent) {
        return file(sender, "Your order is on its way",
                "Good news! Your order is on its way.\nTrack your parcel in your account.\n", sent);
    }

    @Test
    void numberlessShippingNewsJoinsTheOrderUnderWay() {
        Instant t = Instant.parse("2026-06-28T10:00:00Z");
        Long order = confirmation("noreply@clothes.example", "4410", t);
        assertEquals(order, onItsWay("noreply@clothes.example", t.plus(Duration.ofDays(2))));
    }

    @Test
    void anOrderAlreadyDeliveredIsNotJoined() {
        Instant t = Instant.parse("2026-07-01T10:00:00Z");
        Long order = confirmation("noreply@shoes.example", "5520", t);
        file("noreply@shoes.example", "Order #5520 has been delivered",
                "Your order #5520 has been delivered.\n", t.plus(Duration.ofDays(3)));
        assertNotEquals(order, onItsWay("noreply@shoes.example", t.plus(Duration.ofDays(15))));
    }

    @Test
    void theRestOfAnOrderThatComesInPartsJoinsIt() {
        Instant t = Instant.parse("2026-07-02T10:00:00Z");
        Long order = confirmation("noreply@boots.example", "5530", t);
        file("noreply@boots.example", "Order #5530 has been delivered",
                "Your order #5530 has been delivered.\n", t.plus(Duration.ofDays(3)));
        assertEquals(order, onItsWay("noreply@boots.example", t.plus(Duration.ofDays(5))));
    }

    @Test
    void withTwoOrdersUnderWayEachGetsItsOwnNews() {
        Instant t = Instant.parse("2026-07-05T10:00:00Z");
        Long first = confirmation("noreply@hats.example", "6630", t);
        Long second = confirmation("noreply@hats.example", "6631", t.plus(Duration.ofDays(1)));
        assertNotEquals(first, second);
        assertEquals(second, onItsWay("noreply@hats.example", t.plus(Duration.ofDays(3))));
        assertEquals(first, onItsWay("noreply@hats.example", t.plus(Duration.ofDays(4))));
    }
}

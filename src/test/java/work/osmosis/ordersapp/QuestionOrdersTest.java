package work.osmosis.ordersapp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import eu.osmosis.auth.core.SsoCookie;
import jakarta.servlet.http.Cookie;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import work.osmosis.ordersapp.domain.Order;
import work.osmosis.ordersapp.domain.OrderRepository;
import work.osmosis.ordersapp.domain.ReceivedEmail;
import work.osmosis.ordersapp.domain.ReceivedEmailRepository;
import work.osmosis.ordersapp.order.OrderAssembler;

/**
 * Mail found outside the Orders label that reads like an order is shown, and asked about until
 * something vouches for its sender: the rules, mail from the same shop under the label, or the
 * reader's own yes. The reader's no removes it and keeps that sender's mail out. Each test has a
 * shop of its own, because an answer is remembered per sender.
 */
@SpringBootTest(properties = {"management.server.port=0",
        "spring.datasource.url=jdbc:h2:mem:orders-question-test", "spring.datasource.username=sa",
        "spring.datasource.password=", "orders.ingest-token=question-test-ingest",
        "orders.archive-dir=build/test-data/question/archive", "orders.image-dir=build/test-data/question/images",
        "orders.marks-file=build/test-data/question/reader-marks.json"})
@AutoConfigureMockMvc
class QuestionOrdersTest {

    static final FakeAuthServer AUTH = FakeAuthServer.start(AsTheOwner.KEY);

    @org.springframework.test.context.DynamicPropertySource
    static void lookup(org.springframework.test.context.DynamicPropertyRegistry registry) {
        registry.add("osmosis.auth.lookup-url", AUTH::url);
    }

    @Autowired private MockMvc mvc;
    @Autowired private OrderAssembler assembler;
    @Autowired private ReceivedEmailRepository emails;
    @Autowired private OrderRepository orders;
    @Autowired private work.osmosis.ordersapp.domain.KnownSenderRepository knownSenders;
    @Autowired private work.osmosis.ordersapp.order.KnownSenders known;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    private work.osmosis.ordersapp.order.ProductImages images;

    private final Cookie owner = new Cookie(SsoCookie.NAME, AsTheOwner.OWNER_VECTOR);
    private int filed;

    /** Files an email as the mailbox reader would: under the label, or in the archive's folder for mail found outside it. */
    private Long file(boolean outside, String sender, String subject, String body, Instant sent) {
        String path = (outside ? "outside/" : "") + "2026/11/20261101T100000-" + (++filed) + sender.hashCode() + ".eml";
        ReceivedEmail email = new ReceivedEmail("<" + filed + subject.hashCode() + sent + sender + "@test>", subject,
                "Shop", sender, sent, sent, path, body);
        Long id = emails.save(email).getId();
        assembler.process(id);
        return id;
    }

    private Long shipped(boolean outside, String sender, String number, Instant sent) {
        return file(outside, sender, "Your order #" + number + " has shipped",
                "Good news! Your order #" + number + " has been shipped and is on its way.\n", sent);
    }

    private ReceivedEmail email(Long id) {
        return emails.findById(id).orElseThrow();
    }

    private Order orderOf(Long emailId) {
        Long orderId = email(emailId).getOrderId();
        assertThat(orderId).as("read as an order").isNotNull();
        return orders.findById(orderId).orElseThrow();
    }

    private static final Instant T = Instant.parse("2026-11-01T10:00:00Z");

    @Test
    void anOrderFromAShopNothingVouchesForIsShownAndAskedAbout() throws Exception {
        Long mail = shipped(true, "noreply@chargers.example", "7001", T);
        Order order = orderOf(mail);
        assertThat(order.isInQuestion()).isTrue();
        mvc.perform(get("/api/orders/" + order.getId()).cookie(owner).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.order.question").value(true))
                .andExpect(jsonPath("$.order.finished").value(false));
    }

    @Test
    void thePictureOfAnOrderAskedAboutIsNotFetched() throws Exception {
        // Anyone can send a mail that reads like an order: fetching its picture would tell them it was read here.
        // Both mails first: each new one has the open questions read again, which would drop the picture set here.
        Long outside = shipped(true, "noreply@heaters.example", "7021", T);
        Long labelled = shipped(false, "noreply@fans.example", "7022", T);
        Order asked = orderOf(outside);
        asked.setImageUrl("https://heaters.example/products/1.jpg");
        orders.save(asked);
        Order ordinary = orderOf(labelled);
        ordinary.setImageUrl("https://fans.example/products/2.jpg");
        orders.save(ordinary);

        assertThat(orders.imageUrls()).contains("https://fans.example/products/2.jpg")
                .doesNotContain("https://heaters.example/products/1.jpg");
        mvc.perform(get("/api/orders/" + asked.getId() + "/image").cookie(owner)).andExpect(status().isNotFound());
        verify(images, never()).fetch("https://heaters.example/products/1.jpg");

        // Said to be an order after all: from then on it is one like any other.
        asked = orders.findById(asked.getId()).orElseThrow();
        asked.setInQuestion(false);
        orders.save(asked);
        assertThat(orders.imageUrls()).contains("https://heaters.example/products/1.jpg");
    }

    @Test
    void mailUnderTheLabelIsNeverAskedAbout() {
        assertThat(orderOf(shipped(false, "noreply@kettles.example", "7002", T)).isInQuestion()).isFalse();
    }

    @Test
    void aShopTheRulesNameIsNotAskedAbout() {
        // Named as a shop in the database.
        knownSenders.save(new work.osmosis.ordersapp.domain.KnownSender("gadgets.example", "Gadgets", "shop"));
        known.reload();
        assertThat(orderOf(shipped(true, "noreply@gadgets.example", "7003", T)).isInQuestion()).isFalse();
    }

    @Test
    void aShopWithOrdersUnderTheLabelIsNotAskedAbout() {
        shipped(false, "noreply@toasters.example", "7004", T);
        Long outside = shipped(true, "service@toasters.example", "7005", T.plus(Duration.ofDays(40)));
        assertThat(orderOf(outside).isInQuestion()).isFalse();
    }

    @Test
    void labelledMailArrivingLaterAnswersTheQuestionByItself() {
        Long outside = shipped(true, "service@mixers.example", "7006", T);
        assertThat(orderOf(outside).isInQuestion()).isTrue();
        shipped(false, "noreply@mixers.example", "7007", T.plus(Duration.ofDays(40)));
        assertThat(orderOf(outside).isInQuestion()).isFalse();
    }

    @Test
    void anEmailUnderTheLabelAboutTheSameOrderAnswersItToo() {
        Long outside = shipped(true, "service@blenders.example", "7008", T);
        Long labelled = file(false, "noreply@blenders.example", "Your order #7008 has been delivered",
                "Your order #7008 has been delivered.\n", T.plus(Duration.ofDays(2)));
        assertThat(orderOf(labelled).getId()).isEqualTo(orderOf(outside).getId());
        assertThat(orderOf(outside).isInQuestion()).isFalse();
    }

    @Test
    void yesMakesItAnOrdinaryOrderAndCoversTheSendersLaterMail() throws Exception {
        Long mail = shipped(true, "noreply@lamps.example", "7010", T);
        long id = orderOf(mail).getId();
        Wall.Csrf csrf = Wall.csrf(mvc, owner);

        mvc.perform(csrf.on(post("/api/orders/" + id + "/is-order")).cookie(owner).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.question").value(false));
        assertThat(orderOf(mail).isInQuestion()).isFalse();
        // Another address of the same shop, a month on: no question.
        Long later = shipped(true, "service@mail.lamps.example", "7011", T.plus(Duration.ofDays(30)));
        assertThat(orderOf(later).isInQuestion()).isFalse();

        // Taken back, both are asked about again.
        mvc.perform(csrf.on(delete("/api/orders/" + id + "/is-order")).cookie(owner).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.question").value(true));
        assertThat(orderOf(later).isInQuestion()).isTrue();
    }

    @Test
    void noRemovesTheOrderAndKeepsThatSendersMailOut() throws Exception {
        Long mail = shipped(true, "receipts@meals.example", "7020", T);
        long id = orderOf(mail).getId();
        Wall.Csrf csrf = Wall.csrf(mvc, owner);

        String answer = mvc.perform(csrf.on(post("/api/orders/" + id + "/not-order")).cookie(owner)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String undo = JsonPath.read(answer, "$.undo");
        assertThat(undo).isNotBlank();
        assertThat(orders.findById(id)).as("the order is gone").isEmpty();
        assertThat(email(mail).getStatus()).isEqualTo(ReceivedEmail.Status.IGNORED);
        assertThat(email(mail).getStatusReason()).contains("you said");
        mvc.perform(get("/api/orders/" + id).cookie(owner)).andExpect(status().isNotFound());

        // The next one from the same address never becomes an order.
        Long next = shipped(true, "receipts@meals.example", "7021", T.plus(Duration.ofDays(7)));
        assertThat(email(next).getStatus()).isEqualTo(ReceivedEmail.Status.IGNORED);
        assertThat(email(next).getOrderId()).isNull();

        // Taken back, both are orders again, and asked about.
        mvc.perform(csrf.on(delete("/api/not-order/" + undo)).cookie(owner).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk());
        assertThat(orderOf(mail).isInQuestion()).isTrue();
        assertThat(orderOf(next).isInQuestion()).isTrue();
    }

    @Test
    void mailTheReaderFiledUnderTheLabelIsReadWhateverWasSaidAboutItsSender() throws Exception {
        Long mail = shipped(true, "info@sofas.example", "7030", T);
        long id = orderOf(mail).getId();
        Wall.Csrf csrf = Wall.csrf(mvc, owner);
        mvc.perform(csrf.on(post("/api/orders/" + id + "/not-order")).cookie(owner).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk());

        Long labelled = shipped(false, "info@sofas.example", "7031", T.plus(Duration.ofDays(3)));
        assertThat(orderOf(labelled).isInQuestion()).isFalse();
    }

    @Test
    void notAnOrderIsOnlyForAnOrderBeingAskedAbout() throws Exception {
        long id = orderOf(shipped(false, "noreply@ovens.example", "7040", T)).getId();
        Wall.Csrf csrf = Wall.csrf(mvc, owner);
        mvc.perform(csrf.on(post("/api/orders/" + id + "/not-order")).cookie(owner).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isConflict());
        assertThat(orders.findById(id)).isPresent();
    }

    @Test
    void anOrderTheReaderAlreadySettledIsNoLongerAskedAbout() throws Exception {
        Long mail = shipped(true, "noreply@rugs.example", "7050", T);
        long id = orderOf(mail).getId();
        Wall.Csrf csrf = Wall.csrf(mvc, owner);
        mvc.perform(csrf.on(post("/api/orders/" + id + "/delivered")).cookie(owner).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.question").value(false));
    }
}

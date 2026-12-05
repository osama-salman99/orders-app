package work.osmosis.ordersapp.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import work.osmosis.ordersapp.Leader;
import work.osmosis.ordersapp.ShutdownSignal;
import work.osmosis.ordersapp.domain.NeverLabel;
import work.osmosis.ordersapp.domain.NeverLabelRepository;
import work.osmosis.ordersapp.domain.ReceivedEmail;
import work.osmosis.ordersapp.domain.ReceivedEmailRepository;
import work.osmosis.ordersapp.order.SenderAnswers;

/**
 * The mailbox is also searched for order mail that was never filed under the Orders label. What is
 * found is weighed before its body is fetched, kept apart in the archive, and becomes ordinary
 * labelled mail the moment it is filed under the label after all. Gmail is played by a map here.
 */
@SpringBootTest(properties = {"SSO_SIGNING_KEY=outside-test-key", "management.server.port=0",
        "spring.datasource.url=jdbc:h2:mem:orders-outside-test", "spring.datasource.username=sa",
        "spring.datasource.password=", "orders.ingest-token=outside-test-ingest",
        "orders.archive-dir=build/test-data/outside/archive", "orders.image-dir=build/test-data/outside/images",
        "orders.marks-file=build/test-data/outside/reader-marks.json"})
class ReadsOutsideTheLabelTest {

    @Autowired private EmailIngestService ingest;
    @Autowired private EmailArchive archive;
    @Autowired private ObjectMapper json;
    @Autowired private ShutdownSignal shutdown;
    @Autowired private Leader leader;
    @Autowired private SenderAnswers answers;
    @Autowired private ReceivedEmailRepository emails;
    @Autowired private NeverLabelRepository neverLabels;

    /** One message as Gmail holds it. */
    private record Held(String from, String subject, String messageId, List<String> labelIds, Instant landed) {}

    /** Gmail, as far as the reader asks it anything. */
    private final class FakeGmail extends GmailReader {
        final Map<String, Held> mailbox = new LinkedHashMap<>();
        final List<String> underTheLabel = new ArrayList<>();
        final List<String> bodiesFetched = new ArrayList<>();
        String widerAsked;

        FakeGmail() {
            super("client", "secret", "refresh", "label:Orders", "-label:Orders subject:(order OR shipped)",
                    30, Duration.ofHours(2), ingest, json, shutdown, leader, answers, neverLabels);
            // The labels never opened, as the reader set them in the database.
            neverLabels.save(new NeverLabel("Work"));
            neverLabels.save(new NeverLabel("Money"));
        }

        @Override
        JsonNode call(String path) {
            if (path.startsWith("labels")) {
                return json.readTree("{\"labels\":[{\"id\":\"L1\",\"name\":\"Work/A Company\",\"type\":\"user\"},"
                        + "{\"id\":\"L2\",\"name\":\"Other/Customer Support\",\"type\":\"user\"},"
                        + "{\"id\":\"INBOX\",\"name\":\"INBOX\",\"type\":\"system\"}]}");
            }
            if (path.startsWith("messages?")) {
                boolean wider = path.contains("q=-label");
                if (wider) {
                    widerAsked = path;
                }
                StringBuilder ids = new StringBuilder();
                for (String id : mailbox.keySet()) {
                    if (wider != underTheLabel.contains(id)) {
                        ids.append(ids.isEmpty() ? "" : ",").append("{\"id\":\"").append(id).append("\"}");
                    }
                }
                return json.readTree("{\"messages\":[" + ids + "]}");
            }
            String id = path.substring("messages/".length(), path.indexOf('?'));
            Held held = mailbox.get(id);
            if (path.contains("format=raw")) {
                bodiesFetched.add(id);
                String eml = "From: " + held.from + "\r\nTo: reader@inbox.example\r\nSubject: " + held.subject
                        + "\r\nMessage-ID: " + held.messageId + "\r\nDate: Mon, 02 Nov 2026 10:00:00 +0000\r\n"
                        + "Content-Type: text/plain; charset=utf-8\r\n\r\nYour order #8101 has been shipped.\r\n";
                return json.readTree("{\"internalDate\":\"" + held.landed.toEpochMilli() + "\",\"raw\":\""
                        + Base64.getUrlEncoder().encodeToString(eml.getBytes(StandardCharsets.UTF_8)) + "\"}");
            }
            StringBuilder labels = new StringBuilder("\"INBOX\"");
            held.labelIds.forEach(l -> labels.append(",\"").append(l).append('"'));
            return json.readTree("{\"internalDate\":\"" + held.landed.toEpochMilli() + "\",\"labelIds\":[" + labels
                    + "],\"payload\":{\"headers\":[{\"name\":\"Message-ID\",\"value\":\"" + held.messageId + "\"},"
                    + "{\"name\":\"From\",\"value\":\"" + held.from.replace("\"", "\\\"") + "\"},"
                    + "{\"name\":\"Subject\",\"value\":\"" + held.subject + "\"}]}}");
        }
    }

    private ReceivedEmail from(String address) {
        return emails.findAll().stream().filter(e -> address.equals(e.getSenderAddress())).findFirst().orElse(null);
    }

    @Test
    void orderMailFiledElsewhereIsTakenInAndKeptApartAndTheRestIsNeverOpened() {
        Instant yesterday = Instant.now().minus(Duration.ofDays(1));
        FakeGmail gmail = new FakeGmail();
        gmail.mailbox.put("support", new Held("Plug Shop <care@plugs.example>", "Your replacement order has shipped",
                "<m1@plugs.example>", List.of("L2"), yesterday));
        gmail.mailbox.put("nolabel", new Held("Sock Shop <hello@socks.example>", "Your order has shipped",
                "<m2@socks.example>", List.of(), yesterday));
        gmail.mailbox.put("job", new Held("Recruiter <jobs@hiring.example>", "Your work order",
                "<m3@hiring.example>", List.of("L1"), yesterday));
        gmail.mailbox.put("reply", new Held("Hat Shop <help@hats.example>", "Re: my order",
                "<m4@hats.example>", List.of(), yesterday));
        gmail.mailbox.put("person", new Held("A Friend <friend@gmail.com>", "the parcel you shipped",
                "<m5@gmail.com>", List.of(), yesterday));
        gmail.mailbox.put("fresh", new Held("Belt Shop <hello@belts.example>", "Your order has shipped",
                "<m6@belts.example>", List.of(), Instant.now().minus(Duration.ofMinutes(5))));

        gmail.poll();

        assertThat(gmail.widerAsked).as("the first look goes a month back").contains("newer_than%3A30d");
        assertThat(gmail.bodiesFetched).containsExactlyInAnyOrder("support", "nolabel");
        assertThat(from("care@plugs.example").getArchivePath()).startsWith(EmailArchive.OUTSIDE);
        assertThat(from("hello@socks.example").getArchivePath()).startsWith(EmailArchive.OUTSIDE);
        assertThat(from("jobs@hiring.example")).isNull();
        assertThat(from("help@hats.example")).isNull();
        assertThat(from("friend@gmail.com")).isNull();
        assertThat(from("hello@belts.example")).as("too fresh: a filter may still file it under the label").isNull();

        // A later pass looks only a few days back, fetches nothing twice, and still has the fresh one to judge.
        gmail.poll();
        assertThat(gmail.widerAsked).contains("newer_than%3A3d");
        assertThat(gmail.bodiesFetched).hasSize(2);
    }

    @Test
    void mailFiledUnderTheLabelAfterAllBecomesOrdinaryLabelledMail() throws Exception {
        FakeGmail gmail = new FakeGmail();
        gmail.mailbox.put("late", new Held("Cup Shop <hello@cups.example>", "Your order has shipped",
                "<m7@cups.example>", List.of(), Instant.now().minus(Duration.ofDays(2))));
        gmail.poll();
        String outside = from("hello@cups.example").getArchivePath();
        assertThat(outside).startsWith(EmailArchive.OUTSIDE);

        gmail.underTheLabel.add("late");
        gmail.poll();

        ReceivedEmail moved = from("hello@cups.example");
        assertThat(moved.getArchivePath()).isEqualTo(outside.substring(EmailArchive.OUTSIDE.length()));
        assertThat(archive.read(moved.getArchivePath())).as("the bytes moved with it").isNotEmpty();
        assertThat(moved.getExtractorVersion()).as("queued to be read again as labelled mail").isZero();
        assertThat(gmail.bodiesFetched).as("not fetched a second time").containsExactly("late");
    }

    @Test
    void aSenderTheReaderRefusedIsNotFetchedAgain() {
        FakeGmail gmail = new FakeGmail();
        answers.sayNo("receipts@meals.example");
        gmail.mailbox.put("meal", new Held("Meals <receipts@meals.example>", "Your order with Meals",
                "<m8@meals.example>", List.of(), Instant.now().minus(Duration.ofDays(2))));
        gmail.poll();
        assertThat(gmail.bodiesFetched).isEmpty();
        assertThat(from("receipts@meals.example")).isNull();
    }
}

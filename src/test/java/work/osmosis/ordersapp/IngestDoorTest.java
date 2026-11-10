package work.osmosis.ordersapp;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import eu.osmosis.auth.core.SsoCookie;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The one door outside the login: the Cloudflare worker posts mail to {@code /ingest-email} with no
 * cookie and no CSRF token, and the shared secret alone decides. The files a phone fetches before it is
 * signed in (the manifest and its icons) stay open too.
 */
@SpringBootTest(properties = {"SSO_SIGNING_KEY=ingest-test-key", "management.server.port=0",
        "spring.datasource.url=jdbc:h2:mem:orders-ingest-test", "spring.datasource.username=sa",
        "spring.datasource.password=", "orders.ingest-token=" + IngestDoorTest.TOKEN,
        "orders.archive-dir=build/test-data/ingest/archive", "orders.image-dir=build/test-data/ingest/images",
        "orders.marks-file=build/test-data/ingest/reader-marks.json",
        "osmosis.auth.lookup-url=http://127.0.0.1:1/api/me"})
@AutoConfigureMockMvc
class IngestDoorTest {

    static final String TOKEN = "worker-secret-for-tests";

    private static final byte[] MAIL = ("From: Example Shop <orders@example.com>\r\n"
            + "To: orders@mail.example.com\r\n"
            + "Subject: Your order 12345 has been received\r\n"
            + "Date: Mon, 9 Nov 2026 10:00:00 +0100\r\n"
            + "Message-ID: <ingest-door-test@example.com>\r\n"
            + "Content-Type: text/plain; charset=UTF-8\r\n\r\n"
            + "Thank you for your order 12345.\r\n").getBytes(StandardCharsets.UTF_8);

    @Autowired private MockMvc mvc;

    @Test
    void withoutTheSecretMailIsRefusedByTheDoorItselfNeverTheLogin() throws Exception {
        mvc.perform(post("/ingest-email").content(MAIL))
                .andExpect(status().isUnauthorized())
                .andExpect(header().doesNotExist("Location"))
                .andExpect(content().string("bad token"));
        mvc.perform(post("/ingest-email").header("X-Ingest-Token", "guess").content(MAIL))
                .andExpect(status().isUnauthorized())
                .andExpect(header().doesNotExist("Location"))
                .andExpect(content().string("bad token"));
        // A signed-in guest gets the same answer: the door's own check, not the "no access" page.
        Cookie guest = new Cookie(SsoCookie.NAME, TestCookies.v2("ingest-test-key", "guest", TestCookies.inAnHour()));
        mvc.perform(post("/ingest-email").cookie(guest).header("X-Ingest-Token", "guess").content(MAIL))
                .andExpect(status().isUnauthorized())
                .andExpect(content().string("bad token"));
    }

    @Test
    void withTheSecretTheWorkerGetsInWithNoLoginAndNoCsrfToken() throws Exception {
        mvc.perform(post("/ingest-email").header("X-Ingest-Token", TOKEN))
                .andExpect(status().isBadRequest())
                .andExpect(content().string("empty body"));
        mvc.perform(post("/ingest-email").header("X-Ingest-Token", TOKEN).content(MAIL))
                .andExpect(status().isOk());
    }

    @Test
    void whatAPhoneFetchesBeforeSigningInStaysOpen() throws Exception {
        for (String path : new String[] {"/manifest.json", "/icon-192.png", "/icon-512.png", "/icon-maskable-512.png",
                "/startup-dark.png", "/favicon.svg", "/version"}) {
            mvc.perform(get(path)).andExpect(status().isOk());
        }
    }
}

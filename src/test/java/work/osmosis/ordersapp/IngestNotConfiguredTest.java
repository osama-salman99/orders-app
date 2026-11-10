package work.osmosis.ordersapp;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

/** With the shared secret missing, the door refuses all mail outright rather than taking it from anyone. */
@SpringBootTest(properties = {"SSO_SIGNING_KEY=ingest-test-key", "management.server.port=0",
        "spring.datasource.url=jdbc:h2:mem:orders-ingest-off-test", "spring.datasource.username=sa",
        "spring.datasource.password=", "orders.ingest-token=",
        "orders.archive-dir=build/test-data/ingest-off/archive", "orders.image-dir=build/test-data/ingest-off/images",
        "orders.marks-file=build/test-data/ingest-off/reader-marks.json",
        "osmosis.auth.lookup-url=http://127.0.0.1:1/api/me"})
@AutoConfigureMockMvc
class IngestNotConfiguredTest {

    @Autowired private MockMvc mvc;

    @Test
    void noSecretConfiguredMeansNoMailAtAll() throws Exception {
        for (String token : new String[] {null, "", "anything"}) {
            var request = post("/ingest-email").content("Subject: hello\r\n\r\nhi");
            if (token != null) request.header("X-Ingest-Token", token);
            mvc.perform(request)
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(header().doesNotExist("Location"))
                    .andExpect(content().string("ingest not configured"));
        }
    }
}

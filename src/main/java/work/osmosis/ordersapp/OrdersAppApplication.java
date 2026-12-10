package work.osmosis.ordersapp;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Orders: a delivery timeline built out of order email.
 *
 * <p>The mail comes straight from Gmail, or forwarded to an address such as {@code orders@mail.example.com},
 * where a Cloudflare Email Worker (in {@code worker/}) posts the raw message to {@code /ingest-email}. From
 * there the mail is
 * archived verbatim, parsed, and — when it really is an order — turned into a row on the timeline.
 *
 * <p>Two things shape the design. First, <b>the raw message is kept forever</b>: extraction is a
 * pure function of the archived bytes, so when a rule improves, every email ever received can be
 * re-read with it. Nothing is lost by parsing badly today. Second, <b>the filter is not trusted</b>
 * — plenty of what arrives will not be an order at all, so classification is part of the pipeline
 * rather than an assumption about the inbox.
 *
 * <p>Every page is behind the shared SSO wall from auth-core (default-deny). The single
 * exception is the ingest endpoint, which is machine-to-machine and carries its own shared secret.
 */
@SpringBootApplication
// The rules re-read the archive on a timer; see ExtractionRunner for why that is the design.
@EnableScheduling
public class OrdersAppApplication {
    public static void main(String[] args) {
        // A time zone name Java does not know stops the service here, before anything is read in it.
        HomeZone.get();
        SpringApplication.run(OrdersAppApplication.class, args);
    }
}

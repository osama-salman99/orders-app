package work.osmosis.ordersapp.ingest;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import work.osmosis.ordersapp.domain.ReceivedEmail;
import work.osmosis.ordersapp.domain.ReceivedEmailRepository;

/**
 * Takes delivery of a message: archive the bytes, read them, and record the result.
 *
 * <p>Deliberately does no classification and no extraction. Accepting mail must not depend on
 * understanding it — a message in a layout nothing recognises is still worth keeping, and is
 * precisely the one worth keeping.
 */
@Service
public class EmailIngestService {

    private static final Logger log = LoggerFactory.getLogger(EmailIngestService.class);

    private final ReceivedEmailRepository repository;
    private final EmailArchive archive;
    private final MimeReader reader;
    private final List<String> selfAddresses;

    public EmailIngestService(
            ReceivedEmailRepository repository,
            EmailArchive archive,
            MimeReader reader,
            @Value("${orders.self-addresses:}") String selfAddresses) {
        this.repository = repository;
        this.archive = archive;
        this.reader = reader;
        this.selfAddresses =
                Arrays.stream(selfAddresses.split(","))
                        .map(String::strip)
                        .filter(s -> !s.isEmpty())
                        .toList();
    }

    /**
     * @return a short line describing what happened, which the worker logs when something goes wrong
     */
    @Transactional
    public String ingest(byte[] raw) {
        Instant receivedAt = Instant.now();
        String archivePath;
        try {
            archivePath = archive.store(raw, receivedAt);
        } catch (Exception e) {
            // Losing the bytes is the one failure worth refusing the message over: everything else
            // can be recovered by replaying the archive, and this would leave nothing to replay.
            log.error("Could not archive an incoming message", e);
            throw new IllegalStateException("archive write failed", e);
        }

        ParsedEmail parsed;
        try {
            parsed = reader.read(raw, selfAddresses);
        } catch (Exception e) {
            log.warn("Could not parse an incoming message; archived at {}", archivePath, e);
            ReceivedEmail unreadable =
                    new ReceivedEmail(
                            "unparsed:" + archivePath,
                            "(unreadable message)",
                            null,
                            null,
                            null,
                            receivedAt,
                            archivePath,
                            null);
            unreadable.setStatus(ReceivedEmail.Status.ERROR, "Could not parse: " + e.getMessage());
            repository.save(unreadable);
            return "stored unparsed as " + archivePath;
        }

        return repository
                .findByMessageId(parsed.messageId())
                .map(
                        existing -> {
                            // The same email arriving again replaces what we hold and goes back into
                            // the queue: the most recent copy is the one to believe.
                            existing.refreshFrom(
                                    parsed.subject(),
                                    parsed.senderName(),
                                    parsed.senderAddress(),
                                    parsed.sentAt(),
                                    receivedAt,
                                    archivePath,
                                    parsed.text());
                            repository.save(existing);
                            log.info(
                                    "Refreshed email {} from {} ({})",
                                    existing.getId(),
                                    parsed.senderAddress(),
                                    parsed.subject());
                            return "refreshed #" + existing.getId();
                        })
                .orElseGet(
                        () -> {
                            ReceivedEmail saved =
                                    repository.save(
                                            new ReceivedEmail(
                                                    parsed.messageId(),
                                                    parsed.subject(),
                                                    parsed.senderName(),
                                                    parsed.senderAddress(),
                                                    parsed.sentAt(),
                                                    receivedAt,
                                                    archivePath,
                                                    parsed.text()));
                            log.info(
                                    "Received email {} from {} ({}){}",
                                    saved.getId(),
                                    parsed.senderAddress(),
                                    parsed.subject(),
                                    parsed.unwrapped() ? " [unwrapped forward]" : "");
                            return "stored #" + saved.getId();
                        });
    }
}

package work.osmosis.ordersapp.order;

import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import work.osmosis.ordersapp.domain.ReceivedEmail;
import work.osmosis.ordersapp.domain.ReceivedEmailRepository;
import work.osmosis.ordersapp.extract.EmailExtractor;

/**
 * Keeps every stored email read by the current version of the rules.
 *
 * <p>This is the payoff of archiving the raw message: the rules are not applied once at the door and
 * then set in stone. Every email records which generation of the rules last looked at it, and
 * anything behind gets read again — so improving a pattern and bumping
 * {@link EmailExtractor#VERSION} corrects the entire history, not just tomorrow's mail. That is what
 * makes a rules-only approach bearable when the rules are certainly incomplete.
 *
 * <p>It also does the ordinary work of picking up newly arrived mail, since a new email starts at
 * version zero and is therefore behind by definition. One mechanism covers both.
 */
@Component
public class ExtractionRunner {

    private static final Logger log = LoggerFactory.getLogger(ExtractionRunner.class);

    /** Small enough that a full re-read of the archive never loads all of it into memory at once. */
    private static final int BATCH = 100;

    private final ReceivedEmailRepository emails;
    private final OrderAssembler assembler;

    /** Only for the log: says nothing about correctness, but a silent full replay is unnerving. */
    private boolean replayInProgress;

    public ExtractionRunner(ReceivedEmailRepository emails, OrderAssembler assembler) {
        this.emails = emails;
        this.assembler = assembler;
    }

    @Scheduled(initialDelayString = "PT5S", fixedDelayString = "PT10S")
    public void readWhateverIsBehind() {
        List<ReceivedEmail> behind = emails.findByExtractorVersionLessThanOrderByIdAsc(
                EmailExtractor.VERSION, PageRequest.of(0, BATCH));
        if (behind.isEmpty()) {
            if (replayInProgress) {
                log.info("Finished re-reading the archive with version {} of the rules", EmailExtractor.VERSION);
                replayInProgress = false;
            }
            return;
        }
        if (!replayInProgress) {
            long total = emails.countByExtractorVersionLessThan(EmailExtractor.VERSION);
            log.info("Reading {} email(s) with version {} of the rules", total, EmailExtractor.VERSION);
            replayInProgress = true;
        }
        for (ReceivedEmail email : behind) {
            try {
                assembler.process(email.getId());
            } catch (Exception e) {
                // One unreadable email must not stall the queue behind it: mark it and move on.
                log.warn("Could not read email #{}", email.getId(), e);
                markUnreadable(email.getId(), e);
            }
        }
    }

    private void markUnreadable(Long id, Exception cause) {
        emails.findById(id).ifPresent(email -> {
            email.setStatus(ReceivedEmail.Status.ERROR, "the rules could not read it: " + cause.getMessage());
            email.setExtractorVersion(EmailExtractor.VERSION);
            emails.save(email);
        });
    }
}

package work.osmosis.ordersapp.order;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import work.osmosis.ordersapp.domain.ReceivedEmail;
import work.osmosis.ordersapp.domain.ReceivedEmailRepository;
import work.osmosis.ordersapp.ingest.EmailArchive;

/**
 * The reader's answer to "is this an order?", asked about an order built only from mail found
 * outside the Orders label.
 *
 * <p>Either answer is about the sender, not about the one order, so it also settles every other
 * order waiting on the same sender and every email that sender writes later. Each can be taken
 * back, which the page offers for a few seconds after the tap.
 */
@Service
public class ReaderQuestions {

    private final ReceivedEmailRepository emails;
    private final OrderAssembler assembler;
    private final SenderAnswers answers;

    public ReaderQuestions(ReceivedEmailRepository emails, OrderAssembler assembler, SenderAnswers answers) {
        this.emails = emails;
        this.assembler = assembler;
        this.answers = answers;
    }

    /** "Yes, an order": the sites its mail came from send order mail from now on. */
    @Transactional
    public void yes(Long orderId) {
        for (ReceivedEmail email : outsideMailOf(orderId)) {
            answers.say(SenderAnswers.siteKey(email.getSenderAddress()), true);
        }
        assembler.readOutsideMailAgain();
    }

    /** Takes a yes back: the order, and any other from those sites, is asked about again. */
    @Transactional
    public void notSureAfterAll(Long orderId) {
        for (ReceivedEmail email : outsideMailOf(orderId)) {
            answers.takeBack(SenderAnswers.siteKey(email.getSenderAddress()));
        }
        assembler.readOutsideMailAgain();
    }

    /**
     * "Not an order": mail from these addresses, found outside the Orders label, is set aside from
     * now on, so the order goes and nothing like it comes back.
     *
     * @return what to hand to {@link #anOrderAfterAll} to take the answer back
     */
    @Transactional
    public String no(Long orderId) {
        Set<String> senders = new LinkedHashSet<>();
        for (ReceivedEmail email : outsideMailOf(orderId)) {
            if (assembler.asksTheReader(email)) {
                senders.add(email.getSenderAddress());
            }
        }
        List<Long> said = new ArrayList<>();
        for (String sender : senders) {
            Long id = answers.sayNo(sender);
            if (id != null) {
                said.add(id);
            }
        }
        assembler.readOutsideMailAgain();
        return said.stream().map(String::valueOf).collect(Collectors.joining("-"));
    }

    /** Takes a no back: the mail it set aside is read as it was before. */
    @Transactional
    public void anOrderAfterAll(String token) {
        for (String part : token.split("-")) {
            if (part.matches("\\d{1,18}")) {
                answers.takeBack(Long.valueOf(part));
            }
        }
        assembler.readOutsideMailAgain();
    }

    private List<ReceivedEmail> outsideMailOf(Long orderId) {
        return emails.findByOrderIdOrderBySentAtAscIdAsc(orderId).stream()
                .filter(email -> EmailArchive.isOutside(email.getArchivePath()))
                .toList();
    }
}

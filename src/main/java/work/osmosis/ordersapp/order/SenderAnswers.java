package work.osmosis.ordersapp.order;

import java.time.Instant;
import java.util.Locale;
import org.springframework.stereotype.Component;
import work.osmosis.ordersapp.domain.SenderAnswer;
import work.osmosis.ordersapp.domain.SenderAnswerRepository;
import work.osmosis.ordersapp.extract.Senders;

/**
 * The reader's answers about senders found outside the Orders label, looked up by address.
 *
 * <p>Asked once per sender and remembered: "yes" makes every later email from that site an ordinary
 * order, "no" keeps that address's mail out for good. See {@link SenderAnswer} for why the two are
 * kept at different widths.
 */
@Component
public class SenderAnswers {

    private final SenderAnswerRepository answers;

    public SenderAnswers(SenderAnswerRepository answers) {
        this.answers = answers;
    }

    static String siteKey(String address) {
        String site = Senders.siteOf(address);
        return site.isEmpty() ? null : "site:" + site;
    }

    static String addressKey(String address) {
        return address == null || address.isBlank() ? null : "from:" + address.strip().toLowerCase(Locale.ROOT);
    }

    /** True when the reader said this sender's site sends order mail. */
    public boolean trusts(String address) {
        String key = siteKey(address);
        return key != null && answers.findBySender(key).map(SenderAnswer::isSendsOrders).orElse(false);
    }

    /** True when the reader said mail from this address is not about orders. */
    public boolean refuses(String address) {
        String key = addressKey(address);
        return key != null && answers.findBySender(key).map(answer -> !answer.isSendsOrders()).orElse(false);
    }

    /** The reader's no to one address. @return the answer's id, or null without an address */
    public Long sayNo(String address) {
        return say(addressKey(address), false);
    }

    /** Records an answer, replacing an earlier one for the same sender. @return its id, or null without a sender */
    Long say(String key, boolean sendsOrders) {
        if (key == null) {
            return null;
        }
        SenderAnswer answer = answers.findBySender(key).orElse(null);
        if (answer == null) {
            answer = new SenderAnswer(key, sendsOrders, Instant.now());
        } else {
            answer.setSendsOrders(sendsOrders);
            answer.setAnsweredAt(Instant.now());
        }
        return answers.save(answer).getId();
    }

    /** Takes an answer back. @return the sender it was about, or null when it was already gone */
    String takeBack(Long id) {
        SenderAnswer answer = answers.findById(id).orElse(null);
        if (answer == null) {
            return null;
        }
        answers.delete(answer);
        return answer.getSender();
    }

    void takeBack(String key) {
        if (key != null) {
            answers.findBySender(key).ifPresent(answers::delete);
        }
    }
}

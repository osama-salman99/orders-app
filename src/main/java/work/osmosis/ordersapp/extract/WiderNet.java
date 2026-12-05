package work.osmosis.ordersapp.extract;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Which mail outside the Orders label is worth taking in.
 *
 * <p>The app used to read one Gmail label and nothing else, and a label is a decision someone made
 * about a sender. Acme's first email was about a warranty claim, so the whole of acme-electronics.example was
 * filed under customer support, and the email saying the replacement had shipped went there too:
 * the parcel never appeared here. So the mailbox is also searched for mail whose subject talks
 * about an order or a parcel, and this decides which of those finds are read at all.
 *
 * <p>A missed order can sit under almost any label (a hardboard shop's confirmation was filed under
 * Events), so the labels to stay out of are named rather than the ones to look in: mail about jobs,
 * the bank, the town hall or a doctor is never opened. Replies in a conversation are not order mail
 * either, and neither is anything from a person's own mailbox.
 */
public final class WiderNet {

    private WiderNet() {}

    /** A reply or a forward, in the languages the mailbox sees. */
    private static final Pattern A_REPLY = Pattern.compile(
            "^\\s*(?:re|fw|fwd|aw|antw|doorst)\\s*:|^\\s*(?:automatic\\s+reply|automatisch\\s+antwoord|out\\s+of\\s+office)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern ADDRESS = Pattern.compile("<([^<>\\s]+@[^<>\\s]+)>|([^<>\\s\"',;]+@[^<>\\s\"',;]+)");

    /** The bare address in a From header, lower-cased, or an empty string. */
    public static String addressOf(String fromHeader) {
        if (fromHeader == null) {
            return "";
        }
        Matcher found = ADDRESS.matcher(fromHeader);
        String address = "";
        // The last one: a display name may itself be an address, and the real one follows it.
        while (found.find()) {
            address = found.group(1) != null ? found.group(1) : found.group(2);
        }
        return address.toLowerCase(Locale.ROOT);
    }

    /**
     * Whether a message under these labels may be read.
     *
     * @param labels the names of the reader's own labels on the message; none at all is fine
     * @param never the labels that are left alone, with everything nested under them
     */
    public static boolean mayRead(List<String> labels, List<String> never) {
        for (String label : labels) {
            if (under(label, never)) {
                return false;
            }
        }
        return true;
    }

    private static boolean under(String label, List<String> roots) {
        String name = label.strip().toLowerCase(Locale.ROOT);
        for (String root : roots) {
            String r = root.strip().toLowerCase(Locale.ROOT);
            if (!r.isEmpty() && (name.equals(r) || name.startsWith(r + "/"))) {
                return true;
            }
        }
        return false;
    }

    /** Whether a message from this sender with this subject could be order mail at all. */
    public static boolean worthReading(String fromHeader, String subject) {
        String address = addressOf(fromHeader);
        if (address.isEmpty() || Senders.isPersonalMailbox(address) || Senders.neverOrders(address)) {
            return false;
        }
        return subject == null || !A_REPLY.matcher(subject).find();
    }
}

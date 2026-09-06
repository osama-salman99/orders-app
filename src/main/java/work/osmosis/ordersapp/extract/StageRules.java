package work.osmosis.ordersapp.extract;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Reads how far along an order is from the words the email uses.
 *
 * <p>The subject line carries almost all of the signal — "Je bestelling is verzonden", "Woensdag
 * komen we bij je langs", "Bedankt voor je bestelling" — so it is weighted far above the body, where
 * every stage's vocabulary tends to appear at once in footers and help links.
 *
 * <p>The tense trap is worth naming: in Dutch, {@code bezorgd} means both "delivered" and, in
 * {@code wordt bezorgd}, "will be delivered". Matching the bare word would mark half the mailbox as
 * already arrived, so delivery is only recognised in phrases that are unambiguously past.
 */
public final class StageRules {

    private record Signal(Stage stage, Pattern pattern) {}

    /** Checked in this order, so the most final reading of an email wins. */
    private static final List<Signal> SIGNALS = List.of(
            new Signal(Stage.CANCELLED, compile(
                    "geannuleerd|annulering|annuleren\\s+bevestigd|cancell?ed|order\\s+cancell?ation|niet\\s+doorgegaan")),
            new Signal(Stage.RETURNED, compile(
                    "retour\\s*(?:ontvangen|verwerkt|bevestigd)|geretourneerd|return\\s+(?:received|processed|confirmed)"
                            + "|refund(?:ed)?|terugbetaling")),
            new Signal(Stage.DELIVERED, compile(
                    "(?:is|zijn|was|werd|hebben\\s+we|heb\\s+je)\\s+(?:af)?bezorgd|afgeleverd|bezorgd!"
                            + "|(?:has\\s+been|was|is|were)\\s+delivered|successfully\\s+delivered"
                            + "|delivered\\s+(?:your|to)|je\\s+pakket\\s+is\\s+er|package\\s+has\\s+arrived")),
            new Signal(Stage.OUT_FOR_DELIVERY, compile(
                    "out\\s+for\\s+delivery|komen\\s+we\\s+bij\\s+je\\s+langs|bezorgen\\s+we\\s+vandaag"
                            + "|wordt\\s+vandaag\\s+bezorgd|bezorger\\s+is\\s+onderweg|arriving\\s+today"
                            + "|we\\s+will\\s+deliver\\s+between|bezorgen\\s+we\\s+tussen")),
            new Signal(Stage.SHIPPED, compile(
                    "verzonden|onderweg|is\\s+vertrokken|shipp?ed|dispatched|on\\s+(?:its|the)\\s+way"
                            + "|has\\s+left|track\\s*(?:&|and)?\\s*trace|volg\\s+je\\s+pakket|shipment\\s+confirmation"
                            + "|je\\s+pakket\\s+van")),
            new Signal(Stage.PROCESSING, compile(
                    "pakken\\s+we\\s+in|in\\s+behandeling|wordt\\s+voorbereid|being\\s+prepared|preparing\\s+your"
                            + "|processing\\s+your\\s+order|klaargemaakt")),
            new Signal(Stage.ORDERED, compile(
                    "bedankt\\s+voor\\s+je\\s+bestelling|orderbevestiging|order\\s+confirmation"
                            + "|thank\\s+you\\s+for\\s+your\\s+order|bestelling\\s+ontvangen|order\\s+received"
                            + "|we\\s+hebben\\s+je\\s+bestelling|bevestiging\\s+van\\s+je\\s+bestelling"
                            + "|your\\s+order\\s+(?:is\\s+)?confirmed")));

    private StageRules() {}

    private static Pattern compile(String alternatives) {
        return Pattern.compile("(?:" + alternatives + ")", Pattern.CASE_INSENSITIVE);
    }

    /**
     * How far along the email says the order is.
     *
     * @param subject the subject line, which decides on its own whenever it says anything at all
     * @param text the flattened body, consulted only when the subject is silent — and only its
     *     opening, because footers mention every stage there is
     */
    public static Stage read(String subject, String text) {
        Stage fromSubject = firstMatch(subject);
        if (fromSubject != Stage.UNKNOWN) {
            return fromSubject;
        }
        String opening = text == null ? "" : text.substring(0, Math.min(text.length(), 1500));
        return firstMatch(opening);
    }

    private static Stage firstMatch(String where) {
        if (where == null || where.isBlank()) {
            return Stage.UNKNOWN;
        }
        String haystack = where.toLowerCase(Locale.ROOT);
        for (Signal signal : SIGNALS) {
            if (signal.pattern().matcher(haystack).find()) {
                return signal.stage();
            }
        }
        return Stage.UNKNOWN;
    }
}

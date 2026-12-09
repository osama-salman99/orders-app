package work.osmosis.ordersapp.extract;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds parcel tracking numbers in the text of an email.
 *
 * <p>These carry more weight than anything else the rules pull out, because a tracking number is the
 * only thing a shop's email and a carrier's email reliably have in common — it is what lets "your
 * Coolblue order has shipped" and "DHL is coming Wednesday" be recognised as one parcel. A wrong one
 * therefore does real damage: it welds two unrelated orders together.
 *
 * <p>So the patterns come in two strengths, and the difference is the whole design:
 *
 * <ul>
 *   <li><b>Self-identifying</b> — shapes no other number has. UPS numbers start {@code 1Z}, PostNL's
 *       start {@code 3S}, DHL eCommerce's start {@code JVGL}, and international post uses two
 *       letters, nine digits and a country code. These can be picked out of running text safely.
 *   <li><b>Ambiguous</b> — plain runs of digits, which every shop also uses for order numbers,
 *       invoice numbers and phone numbers. In this mailbox a bare ten-digit pattern matches IKEA
 *       order numbers and a bare fourteen-digit one matches a Jordanian phone number. These are only
 *       accepted when a word like "tracking" or "barcode" sits just before them.
 * </ul>
 */
public final class TrackingRules {

    private record SelfIdentifying(String carrier, Pattern pattern) {}

    private static final List<SelfIdentifying> STRONG = List.of(
            new SelfIdentifying("UPS", Pattern.compile("\\b1Z[0-9A-Z]{16}\\b")),
            // Four letters and eight digits is a real PostNL code seen in this mailbox, so the
            // digit run has to start lower than the twelve-or-so most of them use.
            new SelfIdentifying("PostNL", Pattern.compile("\\b3S[A-Z]{0,5}\\d{7,14}\\b")),
            new SelfIdentifying("DHL", Pattern.compile("\\bJVGL\\d{14,22}\\b")),
            // YunExpress, which carries parcels for shops shipping from China (Artshop, Keyshop,
            // Hatshop). Its numbers start with letters, so the "tracking number:" rule below,
            // which wants a digit first, never saw them, and each shipping email became an order
            // of its own with no parcel.
            new SelfIdentifying("YunExpress", Pattern.compile("\\bYT\\d{16}\\b")),
            // The Universal Postal Union's format, used by national post services worldwide.
            new SelfIdentifying("Post", Pattern.compile("\\b[A-Z]{2}\\d{9}[A-Z]{2}\\b")));

    /**
     * The words that make a plain number trustworthy. Dutch and English both appear, often in the
     * same email, and shops are inconsistent about which they use.
     */
    private static final Pattern ANCHORED = Pattern.compile(
            // Whole words only: "zending" sits inside "verzending" (shipping), so C&A's subject
            // "bevestiging van de verzending - <order number>" made its order number a second parcel.
            "\\b(?:track(?:ing|\\s*&\\s*trace|\\s*and\\s*trace)?|trackingnummer|barcode|zendingnummer"
                    // A carrier writing to say something is wrong with a parcel introduces it as
                    // "Zending 2345678901" and nothing else, which left the message with no way of
                    // ever joining the order it was about.
                    + "|zending|verzendnummer|pakketnummer|shipment\\s*(?:number|no|id)|waybill|awb"
                    + "|parcel\\s*(?:number|no)|consignment)"
                    + "[^\\p{Alnum}\\n]{0,20}(?:number|nummer|nr\\.?|no\\.?|code|is|:)?"
                    + "[^\\p{Alnum}\\n]{0,10}([0-9][0-9A-Z-]{7,24})",
            Pattern.CASE_INSENSITIVE);

    /**
     * A heading that announces a list of parcels, with the number on the line below it. DPD writes
     * "Uw bestelling bevat pakketnummer(s):", a blank line, then the number, so the sentence rule
     * above (which never crosses a line) found nothing, and DPD's emails could not join the order
     * they were about.
     */
    private static final Pattern LISTED = Pattern.compile(
            "(?:pakketnummer|parcel\\s*number|trackingnummer|tracking\\s*number|zendingnummer|shipment\\s*number)"
                    + "(?:\\(s\\)|s)\\s*:\\s{0,8}([0-9][0-9A-Z-]{7,24})\\b",
            Pattern.CASE_INSENSITIVE);

    /**
     * "You may track your package here:" and then the bare number on the next line, where a link
     * would usually be. The words between "track" and the number, and the line break, are more than
     * the sentence rule above allows for, so Acme's shipped replacement had no parcel at all.
     */
    private static final Pattern TRACK_HERE = Pattern.compile(
            "\\btrack\\s+(?:your|the|this)\\s+(?:package|parcel|shipment|order|replacement)\\s+here\\s*:?\\s{0,8}"
                    + "([0-9][0-9A-Z-]{7,24})\\b",
            Pattern.CASE_INSENSITIVE);

    /**
     * The carrier a shop names on a line of its own: "Shipping Type:DHLC-Parcel-DHLENDUSER",
     * "Carrier: PostNL". It is the only thing that says who has a parcel whose number is a plain run
     * of digits, and without it the page cannot offer that carrier's tracking page.
     */
    private static final Pattern NAMED_CARRIER = Pattern.compile(
            "(?im)^\\s*(?:shipping\\s*(?:type|method|carrier)|shipped\\s+(?:via|with)|carrier|vervoerder|verzendmethode"
                    + "|verzonden\\s+(?:via|met))\\s*:?\\s*([^\\n]{2,40})$");

    private static final List<String> CARRIER_NAMES = List.of("PostNL", "DHL", "UPS", "DPD", "GLS", "FedEx", "Aramex");

    /** The carrier the email names for its parcels, or an empty string when it names none or several. */
    static String namedCarrier(String prose) {
        Set<String> named = new LinkedHashSet<>();
        Matcher m = NAMED_CARRIER.matcher(prose);
        while (m.find()) {
            String line = m.group(1).toUpperCase(Locale.ROOT);
            for (String carrier : CARRIER_NAMES) {
                if (line.contains(carrier.toUpperCase(Locale.ROOT))) {
                    named.add(carrier);
                }
            }
        }
        return named.size() == 1 ? named.iterator().next() : "";
    }

    /**
     * Tracking numbers also travel inside carrier links. Pulling them out of the query string is
     * more reliable than reading the sentence around them, which is often just "click here".
     */
    private static final Pattern IN_LINK = Pattern.compile(
            "(?:postnl|dhl|ups|dpd|aramex)[^\\s\"'<>]*?[?&](?:b|barcode|tracking-id|tracknum|trackingnumber"
                    + "|parcelnumber|shipmentnumber|pieceid)=([0-9A-Z]{8,26})",
            Pattern.CASE_INSENSITIVE);

    /**
     * The number as the email states it to a machine rather than to a reader.
     *
     * <p>Shops increasingly mark their mail up with schema.org's delivery vocabulary so that a mail
     * client can show a "track this parcel" card, and that markup names the parcel outright. It
     * never reaches the flattened body, because flattening keeps what a person would read and this
     * lives in a script block — so bol's own emails about a parcel appeared to mention no parcel at
     * all, while PostNL's email about the very same one did. The two halves of one delivery sat on
     * the page as two separate orders: a bol order that seemed never to have shipped, and a bare
     * carrier card with nothing in it but a number.
     *
     * <p>Trusted without a keyword nearby because the key <em>is</em> the keyword, and a stronger
     * one than any sentence: the shop has declared, in a format defined elsewhere and meant for
     * machines, that this is the tracking number.
     */
    private static final Pattern STRUCTURED =
            Pattern.compile("\"trackingNumber\"\\s*:\\s*\"([0-9A-Za-z][0-9A-Za-z-]{7,25})\"");

    /** Every link in an email's markup. */
    private static final Pattern HREF = Pattern.compile("href\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE);

    /** A site's address inside a link, also when the link first passes through a click counter. */
    private static final Pattern SITE = Pattern.compile("https?://([^/?#&\\s]+)", Pattern.CASE_INSENSITIVE);

    /** Carriers by a piece of their tracking site's address. */
    private static final List<Map.Entry<String, String>> CARRIER_SITES = List.of(
            Map.entry("ppl.cz", "PPL"),
            Map.entry("postnl", "PostNL"),
            Map.entry("dhl", "DHL"),
            Map.entry("ups.com", "UPS"),
            Map.entry("dpd", "DPD"),
            Map.entry("gls", "GLS"),
            Map.entry("fedex.com", "FedEx"),
            Map.entry("aramex.com", "Aramex"),
            Map.entry("yuntrack.com", "YunExpress"));

    /**
     * The carrier whose tracking page the email itself sends this number to, or an empty string when
     * no link carries it or links to two carriers do.
     *
     * <p>The page a shop links to outranks every guess from words. Acme's shipped replacement says
     * "Shipping Type: DHLC-Parcel" and links the number to PPL, the Czech parcel company that carries
     * it; dhl.com, where the word sent the reader, answered that no such parcel exists.
     */
    static String linkedCarrier(String html, String number) {
        if (html == null || number.isEmpty()) {
            return "";
        }
        Pattern standalone = Pattern.compile("(?<![0-9A-Z])" + Pattern.quote(number) + "(?![0-9A-Z])");
        Set<String> carriers = new LinkedHashSet<>();
        Matcher href = HREF.matcher(html);
        while (href.find()) {
            String link = href.group(1).replace("&amp;", "&");
            try {
                link = URLDecoder.decode(link, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException notEncoded) {
                // A stray "%" in a link that was never encoded; read it as it stands.
            }
            if (!standalone.matcher(link.toUpperCase(Locale.ROOT)).find()) {
                continue;
            }
            // The last site named is the one the reader lands on; earlier ones only count the click.
            String site = "";
            Matcher m = SITE.matcher(link);
            while (m.find()) {
                site = m.group(1).toLowerCase(Locale.ROOT);
            }
            for (Map.Entry<String, String> known : CARRIER_SITES) {
                if (site.contains(known.getKey())) {
                    carriers.add(known.getValue());
                    break;
                }
            }
        }
        return carriers.size() == 1 ? carriers.iterator().next() : "";
    }

    private TrackingRules() {}

    /**
     * Every tracking number the email can be trusted to contain, in the order they were found.
     *
     * @param text the flattened body of the email
     * @param html the body before flattening, or null when there was none. Read only for the
     *     structured markup described on {@link #STRUCTURED}; everything a person can see is
     *     already in the text
     * @param sendingCarrier the carrier that sent the email, if one did — it is the best guess for
     *     any number whose shape does not name its own carrier
     */
    public static Set<TrackingNumber> find(String text, String html, String sendingCarrier) {
        Set<TrackingNumber> found = new LinkedHashSet<>();
        if (html != null && !html.isBlank()) {
            Matcher declared = STRUCTURED.matcher(html);
            while (declared.find()) {
                String number = declared.group(1).toUpperCase(Locale.ROOT);
                found.add(new TrackingNumber(carrierOf(number, sendingCarrier), number));
            }
        }
        if (text == null || text.isBlank()) {
            return relinked(found, html);
        }
        String upper = text.toUpperCase(Locale.ROOT);

        for (SelfIdentifying rule : STRONG) {
            Matcher m = rule.pattern().matcher(upper);
            while (m.find()) {
                // "Post" is a placeholder: if a carrier sent the email, it is the one that knows.
                String carrier = "Post".equals(rule.carrier()) && sendingCarrier != null
                        ? sendingCarrier
                        : rule.carrier();
                found.add(new TrackingNumber(carrier, m.group()));
            }
        }
        Matcher link = IN_LINK.matcher(text);
        while (link.find()) {
            found.add(new TrackingNumber(carrierOfLink(link.group()), link.group(1)));
        }
        // The keyword form reads the prose only. Inside a link the same keyword introduces a page
        // name or a session token — a support message's link token was being read as a parcel
        // number, and since every message in that thread carried the same token it pulled three
        // customer-service replies into an unrelated order.
        String prose = Text.withoutLinks(text);
        // Who has a parcel whose number does not say: the carrier that sent the email, else the one
        // the shop names on a line of its own.
        String carrier = sendingCarrier != null ? sendingCarrier : namedCarrier(prose);
        for (Pattern pattern : List.of(ANCHORED, LISTED, TRACK_HERE)) {
            Matcher anchored = pattern.matcher(prose);
            while (anchored.find()) {
                String candidate = anchored.group(1).toUpperCase(Locale.ROOT);
                if (plausible(candidate) && notAlreadyCovered(found, candidate)) {
                    found.add(new TrackingNumber(carrier, candidate));
                }
            }
        }
        return relinked(found, html);
    }

    /** Each number under the carrier the email links it to, where it links it to one. */
    private static Set<TrackingNumber> relinked(Set<TrackingNumber> found, String html) {
        if (html == null || html.isBlank()) {
            return found;
        }
        Set<TrackingNumber> relinked = new LinkedHashSet<>();
        for (TrackingNumber tracking : found) {
            String linked = linkedCarrier(html, tracking.number());
            relinked.add(linked.isEmpty() ? tracking : new TrackingNumber(linked, tracking.number()));
        }
        return relinked;
    }

    /**
     * Who carries a number that arrived without a sentence around it to say so. The shape is asked
     * first, because {@code 3S…} is PostNL whoever passed the number on; the sender is the fallback,
     * and a shop naming a parcel it has handed over says nothing about who has it.
     */
    private static String carrierOf(String number, String sendingCarrier) {
        for (SelfIdentifying rule : STRONG) {
            if (!"Post".equals(rule.carrier()) && rule.pattern().matcher(number).matches()) {
                return rule.carrier();
            }
        }
        return sendingCarrier == null ? "" : sendingCarrier;
    }

    private static String carrierOfLink(String link) {
        String lower = link.toLowerCase(Locale.ROOT);
        if (lower.contains("postnl")) {
            return "PostNL";
        }
        if (lower.contains("dhl")) {
            return "DHL";
        }
        if (lower.contains("ups")) {
            return "UPS";
        }
        if (lower.contains("dpd")) {
            return "DPD";
        }
        if (lower.contains("aramex")) {
            return "Aramex";
        }
        return "";
    }

    /**
     * Rejects the shapes that a keyword can drag in by accident: dates, prices, years, and anything
     * short enough to be an order number rather than a parcel number.
     */
    private static boolean plausible(String candidate) {
        String bare = candidate.replace("-", "");
        if (bare.length() < 8 || bare.length() > 26) {
            return false;
        }
        // Every carrier whose numbers contain letters announces itself in the shape of the number
        // and is matched above; what is left for a keyword to introduce is a plain run of digits.
        // Insisting on that throws away the random mixed-case tokens that live in support emails.
        return bare.chars().allMatch(Character::isDigit);
    }

    /** Skips a weak match that is really just part of a number a strong pattern already found. */
    private static boolean notAlreadyCovered(Set<TrackingNumber> found, String candidate) {
        return found.stream().noneMatch(t -> t.number().contains(candidate) || candidate.contains(t.number()));
    }
}

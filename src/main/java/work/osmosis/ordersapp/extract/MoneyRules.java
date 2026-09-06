package work.osmosis.ordersapp.extract;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds what an order cost.
 *
 * <p>Only the total is wanted, and an email is full of other amounts — item prices, shipping, VAT,
 * discounts, and a footer offering ten euros off the next order. So the amount is never taken by
 * shape alone: it has to follow a word that means "this is the total", and the more specific words
 * are tried first so that "total" does not win over "total to pay" in an email containing both.
 */
public final class MoneyRules {

    /** Most specific first — the first phrase that matches anywhere is the one believed. */
    private static final List<Pattern> TOTAL_PHRASES = List.of(
            compile("totaalbedrag|total\\s*amount|amount\\s*paid|bedrag\\s*betaald|grand\\s*total"),
            compile("te\\s*betalen|order\\s*total|totaal\\s*bestelling|totaal\\s*te\\s*voldoen"),
            compile("totaal|total"));

    /**
     * An amount in euros, dollars or Jordanian dinars, with the symbol on either side. Both decimal
     * conventions appear — Dutch mail writes {@code 42,00} and English mail {@code 42.00}.
     */
    private static final String AMOUNT = "(\\d{1,3}(?:[.,]\\d{3})*(?:[.,]\\d{1,2})?)";

    private static final Pattern SYMBOL_FIRST = Pattern.compile("(€|\\$|£|EUR|USD|JOD)\\s*" + AMOUNT);
    private static final Pattern SYMBOL_LAST = Pattern.compile(AMOUNT + "\\s*(€|\\$|£|EUR|USD|JOD)");

    private MoneyRules() {}

    private static Pattern compile(String phrase) {
        return Pattern.compile("(?:" + phrase + ")\\b[^\\n]{0,40}", Pattern.CASE_INSENSITIVE);
    }

    /** The order's total as it should be shown, or null when the email did not state one. */
    public static String findTotal(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        for (Pattern phrase : TOTAL_PHRASES) {
            Matcher line = phrase.matcher(text);
            while (line.find()) {
                String amount = amountIn(line.group());
                if (amount != null) {
                    return amount;
                }
            }
        }
        return null;
    }

    private static String amountIn(String fragment) {
        Matcher first = SYMBOL_FIRST.matcher(fragment);
        if (first.find()) {
            return format(first.group(1), first.group(2));
        }
        Matcher last = SYMBOL_LAST.matcher(fragment);
        if (last.find()) {
            return format(last.group(2), last.group(1));
        }
        return null;
    }

    private static String format(String symbol, String amount) {
        String currency = switch (symbol.toUpperCase(java.util.Locale.ROOT)) {
            case "EUR" -> "€";
            case "USD" -> "$";
            case "GBP" -> "£";
            default -> symbol;
        };
        return currency.length() == 1 ? currency + " " + amount : currency + " " + amount;
    }
}

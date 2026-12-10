package work.osmosis.ordersapp.domain;

import java.nio.charset.Charset;

/**
 * Some senders write their mail in the Windows character set but label it Latin-1. The two agree
 * on every letter except a handful of punctuation marks (dashes, curly quotes, the euro sign),
 * which then arrive as invisible control characters and show as empty boxes: a
 * "Has Shipped – RMA..." subject loses its dash this way. Those control characters never belong in a
 * real email, so each is read as the Windows character it stood for.
 */
public final class Windows1252 {

    private static final Charset WINDOWS = Charset.forName("windows-1252");

    private Windows1252() {
    }

    public static String repaired(String text) {
        if (text == null || text.chars().noneMatch(Windows1252::isStray)) {
            return text;
        }
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (!isStray(c)) {
                out.append(c);
                continue;
            }
            String meant = new String(new byte[] {(byte) c}, WINDOWS);
            // Five codes mean nothing in the Windows set either: drop them rather than show a box.
            if (meant.length() == 1 && !isStray(meant.charAt(0)) && meant.charAt(0) != '\uFFFD') {
                out.append(meant);
            }
        }
        return out.toString();
    }

    private static boolean isStray(int c) {
        return c >= 0x80 && c <= 0x9F;
    }
}

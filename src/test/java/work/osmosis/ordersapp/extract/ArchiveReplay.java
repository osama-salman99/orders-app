package work.osmosis.ordersapp.extract;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import work.osmosis.ordersapp.ingest.MimeReader;
import work.osmosis.ordersapp.ingest.ParsedEmail;

/**
 * Reads a copy of the mail archive with the current rules and writes one line per email, so a rule
 * change can be judged on every real email before it ships: run it before and after the change and
 * diff the two files. Skipped unless pointed at a copy:
 *
 * <pre>./gradlew test --tests '*ArchiveReplay' -Dreplay.dir=&lt;archive copy&gt; -Dreplay.out=&lt;file&gt;
 *     [-Dreplay.self=&lt;file holding ORDERS_SELF_ADDRESSES&gt;]</pre>
 *
 * The output holds subjects and parcel numbers, so it belongs in a scratch folder, never the repo.
 */
class ArchiveReplay {

    @Test
    void replay() throws Exception {
        String dir = System.getProperty("replay.dir");
        String out = System.getProperty("replay.out");
        assumeTrue(dir != null && out != null, "no archive copy given");
        List<String> self = new ArrayList<>();
        String selfFile = System.getProperty("replay.self");
        if (selfFile != null) {
            for (String a : Files.readString(Path.of(selfFile)).trim().split(",")) {
                if (!a.isBlank()) self.add(a.trim().toLowerCase());
            }
        }
        MimeReader mime = new MimeReader();
        EmailExtractor extractor = new EmailExtractor();
        List<String> lines = new ArrayList<>();
        try (Stream<Path> files = Files.walk(Path.of(dir))) {
            for (Path p : files.filter(f -> f.toString().endsWith(".eml")).sorted().toList()) {
                byte[] raw = Files.readAllBytes(p);
                String name = p.getFileName().toString();
                try {
                    ParsedEmail e = mime.read(raw, self);
                    EmailFacts f = extractor.read(e.subject(), e.senderAddress(), e.senderName(), e.text(),
                            mime.htmlOf(raw), e.sentAt());
                    lines.add(String.join("\t", name,
                            f.order() ? "ORDER" : "IGNORED:" + f.ignoredBecause(),
                            f.shopKey() + "=" + f.shopName(),
                            String.valueOf(f.stage()),
                            new TreeSet<>(f.orderNumbers()).toString(),
                            new TreeSet<>(f.unlabelledCodes()).toString(),
                            new TreeSet<>(f.tracking().stream().map(String::valueOf).toList()).toString(),
                            String.valueOf(f.delivery()),
                            String.valueOf(f.total()),
                            String.valueOf(f.itemSummary()),
                            String.valueOf(e.subject()).replaceAll("\\s+", " ")));
                } catch (Exception ex) {
                    lines.add(name + "\tUNREADABLE\t" + ex);
                }
            }
        }
        Files.write(Path.of(out), lines);
        System.out.println("replayed " + lines.size() + " emails into " + out + " " + Arrays.asList());
    }
}

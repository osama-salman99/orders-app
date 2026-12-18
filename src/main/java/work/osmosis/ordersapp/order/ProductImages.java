package work.osmosis.ordersapp.order;

import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Keeps a local copy of each product picture, so the page never asks a retailer for one.
 *
 * <p>The alternative — putting the shop's URL straight into an {@code <img>} tag — was rejected for
 * three reasons, in increasing order of seriousness. The links rot: retailer image URLs carry
 * resizing and signing parameters and stop working after a while, so a page that reads back over a
 * year of orders would fill up with broken pictures. The pictures are outside the login wall that
 * everything else here sits behind. And every time the page were opened, each shop would be told
 * that this person is looking at their old order right now — which is a page-load beacon that the
 * reader never asked for and cannot see.
 *
 * <p>So the picture is fetched once, from here, and served from disk afterwards. Fetching is
 * deliberately timid: a short timeout, a size ceiling, and a refusal to store anything that does not
 * come back declaring itself an image. A failure is remembered as a failure for a while rather than
 * retried on every page load, because the common cause is a retailer that will not serve this
 * machine at all — some block a server's address outright — and hammering it changes nothing.
 *
 * <p>The link comes out of an email, and anyone can send an email. So only public web addresses are
 * fetched, never this server, its network or anything private: the name is looked up and checked
 * first, the request then goes to exactly the address that was checked (so a name that changes its
 * answer in between cannot lead inside), and every redirect is checked the same way.
 */
@Component
public class ProductImages {

    private static final Logger log = LoggerFactory.getLogger(ProductImages.class);

    /** Big enough for any product photograph, small enough that a surprise cannot fill the disk. */
    private static final long MAX_BYTES = 3L * 1024 * 1024;

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    /** How long a shop that refused us is left alone before trying again. */
    private static final Duration RETRY_AFTER = Duration.ofDays(7);

    private static final Set<String> ALLOWED =
            Set.of("image/jpeg", "image/png", "image/webp", "image/gif", "image/avif");

    /**
     * What to say we can display. AVIF is deliberately left out of it.
     *
     * <p>A retailer's image service reads this line and picks a format from it, and asking for AVIF
     * is asking to be given one: with it listed first, twenty-one of the thirty pictures that could
     * not be shown came back as AVIF — including every Coolblue photograph. It is a fine format and
     * modern browsers read it, but it is the newest of the four and the only one an older phone might
     * not have, and there is no reason to be handed the format with the narrowest reach when the same
     * service will send an ordinary JPEG for the asking. It stays in the accepted list above for the
     * case where a shop sends one regardless.
     */
    private static final String ACCEPT = "image/webp,image/jpeg,image/png,*/*;q=0.8";

    /**
     * Some retailers answer a bare programmatic request with a refusal and the same request with a
     * browser's user-agent with the picture. Saying we are a browser is accurate enough — a browser
     * is exactly what will display this — and it is the difference between a picture and a blank.
     */
    private static final String USER_AGENT =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36";

    /** How many redirects a picture may take before it is given up on. */
    static final int HOPS = 5;

    static final String CURL = "/usr/bin/curl";

    private final Path root;

    public ProductImages(@Value("${orders.image-dir:./data/images}") String imageDir) throws IOException {
        this.root = Path.of(imageDir).toAbsolutePath().normalize();
        Files.createDirectories(root);
        log.info("Product pictures cached at {}", root);
    }

    /** A picture already on disk, if there is one. */
    public Optional<Stored> cached(String url) {
        if (url == null || url.isBlank()) {
            return Optional.empty();
        }
        String name = nameOf(url);
        for (String extension : new String[] {"jpg", "png", "webp", "gif", "avif"}) {
            Path file = root.resolve(name + "." + extension);
            if (Files.isReadable(file)) {
                return Optional.of(new Stored(file, contentTypeOf(extension)));
            }
        }
        return Optional.empty();
    }

    /**
     * Fetches the picture and keeps it, or reports that it could not be had.
     *
     * <p>Never throws: a picture is a nicety, and no failure to get one is worth turning into an
     * error the reader has to look at.
     */
    public Optional<Stored> fetch(String url) {
        Optional<Stored> already = cached(url);
        if (already.isPresent()) {
            return already;
        }
        Path failure = root.resolve(nameOf(url) + ".failed");
        if (recentlyFailed(failure)) {
            return Optional.empty();
        }
        try {
            Fetched response = download(biggerIfWeCan(url));
            if (response.status() != 200) {
                return give(failure, url, "answered " + response.status());
            }
            String type = response.type().split(";")[0].trim().toLowerCase(Locale.ROOT);
            if (!ALLOWED.contains(type)) {
                return give(failure, url, "sent " + (type.isEmpty() ? "no content type" : type));
            }
            byte[] bytes = response.body();
            if (bytes.length == 0 || bytes.length > MAX_BYTES) {
                return give(failure, url, bytes.length == 0 ? "sent nothing" : "sent too much");
            }
            // Kept at the size the page shows it, not the size the shop made it; see PictureShrinker.
            Optional<byte[]> small = PictureShrinker.smaller(bytes);
            if (small.isPresent()) {
                bytes = small.get();
                type = "image/jpeg";
            }
            Path target = root.resolve(nameOf(url) + "." + extensionOf(type));
            store(target, bytes);
            Files.deleteIfExists(failure);
            return Optional.of(new Stored(target, type));
        } catch (InterruptedException e) {
            // Being interrupted means shutdown, not a shop that will not talk to us: put the flag
            // back so the caller's loop can see it and stop, and do not blame the retailer for it by
            // writing a failure that would keep this picture unfetched for a week.
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (Exception e) {
            return give(failure, url, e.toString());
        }
    }

    /**
     * Shrinks the pictures stored at the size the shop sent them, before PictureShrinker existed; how many it shrank.
     * A picture is swapped for its small copy in one move, so a request at that moment gets one or the other whole.
     */
    public int shrinkStored(BooleanSupplier stop) {
        List<Path> files;
        try (Stream<Path> listing = Files.list(root)) {
            files = listing.toList();
        } catch (IOException e) {
            log.warn("Could not list the stored pictures: {}", e.toString());
            return 0;
        }
        int shrunk = 0;
        for (Path file : files) {
            if (stop.getAsBoolean()) {
                break;
            }
            String name = file.getFileName().toString();
            int dot = name.lastIndexOf('.');
            if (dot <= 0 || !SHRINKABLE.contains(name.substring(dot + 1))) {
                continue;
            }
            try {
                if (Files.size(file) <= PictureShrinker.SMALL_ENOUGH) {
                    continue;
                }
                Optional<byte[]> small = PictureShrinker.smaller(Files.readAllBytes(file));
                if (small.isEmpty()) {
                    continue;
                }
                Path target = root.resolve(name.substring(0, dot) + ".jpg");
                store(target, small.get());
                if (!target.equals(file)) {
                    Files.deleteIfExists(file);
                }
                shrunk++;
            } catch (IOException e) {
                log.debug("Left {} as it is: {}", name, e.toString());
            }
        }
        return shrunk;
    }

    /** What a shop answered: its status, its content type and up to one byte more than {@link #MAX_BYTES}. */
    record Fetched(int status, String type, byte[] body) {}

    /** A checked web address and the one public address it is visited at. */
    record Target(URI uri, InetAddress address) {}

    /**
     * One picture, following up to {@link #HOPS} redirects, each checked again. curl does the asking,
     * because it can be told to connect to the very address that was checked while still sending the
     * shop's own name (and checking its certificate against it), which Java's client cannot.
     */
    Fetched download(String link) throws IOException, InterruptedException {
        Target to = check(link);
        for (int hop = 0; hop <= HOPS; hop++) {
            URI uri = to.uri();
            int port = uri.getPort() != -1 ? uri.getPort() : "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
            String ip = to.address().getHostAddress();
            if (to.address() instanceof Inet6Address) {
                ip = "[" + ip.replaceFirst("%.*$", "") + "]";
            }
            List<String> cmd = List.of(CURL, "-sS", "--proto", "=http,https",
                    "--max-time", String.valueOf(TIMEOUT.toSeconds() * 2), "--connect-timeout", String.valueOf(TIMEOUT.toSeconds()),
                    "--max-filesize", String.valueOf(MAX_BYTES),
                    "--resolve", uri.getHost() + ":" + port + ":" + ip,
                    "-A", USER_AGENT, "-H", "Accept: " + ACCEPT,
                    "-w", "%{stderr}\n@@%{http_code}\n%{content_type}\n%{redirect_url}\n", "-o", "-", "--", uri.toASCIIString());
            Process p = new ProcessBuilder(cmd).start();
            p.getOutputStream().close();
            byte[] body;
            String said;
            try (InputStream out = p.getInputStream(); InputStream err = p.getErrorStream()) {
                CompletableFuture<String> tail = CompletableFuture.supplyAsync(() -> {
                    try {
                        return new String(err.readNBytes(16_384), StandardCharsets.UTF_8);
                    } catch (IOException e) {
                        return "";
                    }
                });
                body = out.readNBytes((int) MAX_BYTES + 1);
                if (body.length > MAX_BYTES) {
                    p.destroyForcibly();
                    return new Fetched(200, "", body);
                }
                if (!p.waitFor(TIMEOUT.toSeconds() * 2 + 3, TimeUnit.SECONDS)) {
                    p.destroyForcibly();
                    throw new IOException("no answer in time");
                }
                said = tail.get(3, TimeUnit.SECONDS);
            } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
                p.destroyForcibly();
                throw new IOException("no answer", e);
            } catch (InterruptedException e) {
                p.destroyForcibly();
                throw e;
            }
            int at = said.lastIndexOf("@@");
            String[] lines = at < 0 ? new String[0] : said.substring(at + 2).split("\n", -1);
            int code = lines.length > 0 && lines[0].strip().matches("\\d{3}") ? Integer.parseInt(lines[0].strip()) : 0;
            String type = lines.length > 1 ? lines[1].strip() : "";
            String next = lines.length > 2 ? lines[2].strip() : "";
            if (code == 0) {
                String why = at < 0 ? said : said.substring(0, at);
                throw new IOException("no answer: " + why.strip().lines().findFirst().orElse("curl exited " + p.exitValue()));
            }
            if (code >= 300 && code < 400 && !next.isEmpty()) {
                to = check(next);
                continue;
            }
            return new Fetched(code, type, body);
        }
        throw new IOException("too many redirects");
    }

    private static final Pattern NUMERIC_HOST = Pattern.compile("(?i)(0x[0-9a-f]*|[0-9]+)(\\.(0x[0-9a-f]*|[0-9]+))*\\.?");
    private static final Pattern PLAIN_IPV4 =
            Pattern.compile("((25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])\\.){3}(25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])");

    /** Only http(s) to a public address on the usual ports: never this server, its network or anything private. */
    static Target check(String link) throws IOException {
        URI uri;
        try {
            uri = new URI(link.strip());
        } catch (Exception e) {
            throw new IOException("not a web address");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!(scheme.equals("https") || scheme.equals("http")) || uri.getHost() == null || uri.getRawUserInfo() != null) {
            throw new IOException("not a plain web address");
        }
        if (uri.getPort() != -1 && uri.getPort() != 80 && uri.getPort() != 443) {
            throw new IOException("refused port " + uri.getPort());
        }
        // A number-only host must be written the one plain way: Java reads 0177.0.0.1 with a decimal 177, but curl
        // reads it as octal, 127.0.0.1, so the address checked here would not be the one visited.
        String host = uri.getHost();
        if (NUMERIC_HOST.matcher(host).matches() && !PLAIN_IPV4.matcher(host).matches()) {
            throw new IOException("refused an oddly written address");
        }
        InetAddress[] all;
        try {
            all = InetAddress.getAllByName(host);
        } catch (UnknownHostException e) {
            throw new IOException("no such host");
        }
        for (InetAddress a : all) {
            if (!isPublic(a)) {
                throw new IOException("refused a private address");
            }
        }
        return new Target(uri, all[0]);
    }

    static boolean isPublic(InetAddress a) {
        if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress() || a.isMulticastAddress()) {
            return false;
        }
        byte[] b = a.getAddress();
        if (a instanceof Inet4Address) {
            int x = b[0] & 0xff, y = b[1] & 0xff;
            // Shared address space (carrier NAT, also Tailscale-style networks), "this network", and the reserved rest.
            return !(x == 0 || (x == 100 && y >= 64 && y <= 127) || (x == 192 && y == 0 && (b[2] & 0xff) == 0) || x >= 240
                    || (x == 198 && (y == 18 || y == 19)));
        }
        if (a instanceof Inet6Address) {
            // Unique local addresses (fc00::/7), and IPv4 addresses written the IPv6 way are judged as IPv4.
            if ((b[0] & 0xfe) == 0xfc) {
                return false;
            }
            boolean mapped = true;
            for (int i = 0; i < 10; i++) {
                mapped &= b[i] == 0;
            }
            // Both the ::ffff:a.b.c.d form and the older ::a.b.c.d form are an IPv4 address underneath.
            boolean compatible = mapped && b[10] == 0 && b[11] == 0;
            if (compatible || (mapped && (b[10] & 0xff) == 0xff && (b[11] & 0xff) == 0xff)) {
                return isPublicIpv4(b[12], b[13], b[14], b[15]);
            }
            // Other ways an IPv6 address carries an IPv4 one, each judged by the address inside: the translation
            // prefix 64:ff9b::/96 (its sibling 64:ff9b:1::/48 is for private networks only) and 6to4 (2002::/16).
            if (b[0] == 0 && b[1] == 0x64 && (b[2] & 0xff) == 0xff && (b[3] & 0xff) == 0x9b) {
                boolean wellKnown = true;
                for (int i = 4; i < 12; i++) {
                    wellKnown &= b[i] == 0;
                }
                return wellKnown && isPublicIpv4(b[12], b[13], b[14], b[15]);
            }
            if (b[0] == 0x20 && b[1] == 0x02) {
                return isPublicIpv4(b[2], b[3], b[4], b[5]);
            }
            // Teredo (2001:0::/32) hides an address behind a tunnel nobody runs any more, and 2001:db8::/32
            // exists only for examples in documentation: no shop serves pictures from either.
            if (b[0] == 0x20 && b[1] == 0x01 && ((b[2] == 0 && b[3] == 0) || (b[2] == 0x0d && (b[3] & 0xff) == 0xb8))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isPublicIpv4(byte a, byte b, byte c, byte d) {
        try {
            return isPublic(InetAddress.getByAddress(new byte[] {a, b, c, d}));
        } catch (UnknownHostException e) {
            return false;
        }
    }

    private static final Set<String> SHRINKABLE = Set.of("jpg", "png", "webp", "gif");

    private void store(Path target, byte[] bytes) throws IOException {
        Path temp = Files.createTempFile(root, "fetching-", ".part");
        try {
            Files.write(temp, bytes);
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private Optional<Stored> give(Path failure, String url, String why) {
        log.debug("No picture from {}: {}", url, why);
        try {
            Files.writeString(failure, why);
        } catch (IOException ignored) {
            // Not being able to remember the failure only costs a retry.
        }
        return Optional.empty();
    }

    private boolean recentlyFailed(Path failure) {
        try {
            return Files.exists(failure)
                    && Files.getLastModifiedTime(failure).toInstant().isAfter(java.time.Instant.now().minus(RETRY_AFTER));
        } catch (IOException e) {
            return false;
        }
    }

    /** A picture on disk, with the type to serve it as. */
    public record Stored(Path file, String contentType) {}

    /**
     * Amazon writes the size it will send into the address, and what its emails ask for is 90 pixels
     * square — a thumbnail for a line in a table, too small to look at anywhere else. Asking the same
     * server for the same picture at 500 costs nothing and is not a trick: the number is Amazon's own,
     * and the larger sizes are what its own product pages use.
     *
     * <p>Only Amazon, and only when the size it names is smaller than what is wanted. Every other shop
     * is asked for exactly the address its email gave, because guessing at a size a CDN did not
     * advertise gets a 404 rather than a bigger picture.
     */
    private static final Pattern AMAZON_SIZE = Pattern.compile("(?<=\\.)_(S[SLXY])(\\d{2,3})_(?=\\.)");

    private static final int WANTED = 500;

    static String biggerIfWeCan(String url) {
        if (!url.contains("media-amazon.com/images/")) {
            return url;
        }
        Matcher size = AMAZON_SIZE.matcher(url);
        if (!size.find() || number(size.group(2)) >= WANTED) {
            return url;
        }
        return new StringBuilder(url)
                .replace(size.start(), size.end(), "_" + size.group(1) + WANTED + "_")
                .toString();
    }

    private static int number(String digits) {
        try {
            return Integer.parseInt(digits);
        } catch (NumberFormatException e) {
            return Integer.MAX_VALUE;
        }
    }

    /** Named after the address rather than the order, so two orders of one thing share a file. */
    private static String nameOf(String url) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(url.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, 16);
        } catch (Exception e) {
            return Integer.toHexString(url.hashCode());
        }
    }

    private static String extensionOf(String contentType) {
        return switch (contentType) {
            case "image/png" -> "png";
            case "image/webp" -> "webp";
            case "image/gif" -> "gif";
            case "image/avif" -> "avif";
            default -> "jpg";
        };
    }

    private static String contentTypeOf(String extension) {
        return switch (extension) {
            case "png" -> "image/png";
            case "webp" -> "image/webp";
            case "gif" -> "image/gif";
            case "avif" -> "image/avif";
            default -> "image/jpeg";
        };
    }
}

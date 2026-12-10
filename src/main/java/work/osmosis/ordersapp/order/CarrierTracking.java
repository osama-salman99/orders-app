package work.osmosis.ordersapp.order;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import work.osmosis.ordersapp.Leader;
import work.osmosis.ordersapp.ShutdownSignal;
import work.osmosis.ordersapp.domain.Order;
import work.osmosis.ordersapp.domain.OrderRepository;
import work.osmosis.ordersapp.domain.ReceivedEmail;
import work.osmosis.ordersapp.domain.ReceivedEmailRepository;
import work.osmosis.ordersapp.extract.Stage;
import work.osmosis.ordersapp.extract.TrackingNumber;

/**
 * Asks the carrier itself — PostNL or DHL — when each open order's parcels are coming.
 *
 * <p>The dates on the page used to come only from emails, and a carrier's emails rarely carry one:
 * PostNL's "a parcel is on its way" mail just links to the tracking page, which is where the day —
 * and on the day itself, a time slot — actually lives. So every half hour, each order that is still
 * open and has a PostNL or DHL barcode is looked up there, and what comes back is stored on the
 * order for the rebuild to prefer over whatever the emails said.
 *
 * <p>An order is asked about until the carrier itself says the parcel was delivered or collected —
 * not merely until an email says so, because PostNL's "Afgeleverd" mail is also what it sends when
 * a parcel is left at a pickup point, and that one still has to be picked up. And new mail on an
 * order, which is usually what brings the barcode in the first place, is looked up within a minute
 * instead of waiting for the next half-hourly round.
 *
 * <p>Nothing happens without a delivery postcode: PostNL will not describe a parcel from its
 * barcode alone, and DHL's and PPL's "delivered" is only believed for a parcel addressed to that
 * postcode (see {@link DhlParcel} and {@link PplParcel}).
 */
@Component
public class CarrierTracking {

    private static final Logger log = LoggerFactory.getLogger(CarrierTracking.class);
    private static final Duration TIMEOUT = Duration.ofSeconds(20);

    /**
     * How long after its last email an order is still worth asking about. PostNL forgets parcels
     * after a few weeks anyway, and an order silent for this long is for the reader to settle.
     */
    private static final Duration RECENT = Duration.ofDays(60);

    /**
     * How long PostNL's own "delivered" is still checked again. It has said so for a parcel that had
     * only reached a pickup point and taken it back within the hour; an order it had closed was then
     * never asked about again, and stayed "Delivered" while the parcel waited to be collected.
     */
    private static final Duration SETTLING = Duration.ofDays(2);

    private final OrderRepository orders;
    private final ReceivedEmailRepository emails;
    private final OrderAssembler assembler;
    private final ObjectMapper json;
    private final String postcode;
    private final ShutdownSignal shutdown;
    private final Leader leader;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

    /** Where PPL's tracking page sends its questions, and with which key; see {@link #askPpl}. */
    private static final Pattern PPL_ADDRESS = Pattern.compile("\"WIDGET_API_URL\"\\s*:\\s*\"(https://[^\"]+)\"");
    private static final Pattern PPL_KEY = Pattern.compile("\"APIGEE_WIDGET_KEY\"\\s*:\\s*\"([^\"]+)\"");

    /** PPL's tracking address and key, read from its page the first time a PPL parcel is asked about. */
    private volatile String[] pplPage;

    /**
     * When each order was last tried, answered or not. The minute-by-minute check for new mail goes
     * by this, so a barcode PostNL does not recognise is not asked about again every minute.
     */
    private final Map<Long, Instant> lastTried = new ConcurrentHashMap<>();

    /**
     * Orders the carrier has nothing more to say about, though they are not delivered: the parcel
     * was handed over at an address that is not the reader's, days ago. Kept with the time of the
     * order's last email, so that new mail starts the asking again. Only in memory: after a restart
     * each is asked about once more and lands here again.
     */
    private final Map<Long, Instant> nothingMoreToSay = new ConcurrentHashMap<>();

    public CarrierTracking(
            OrderRepository orders,
            ReceivedEmailRepository emails,
            OrderAssembler assembler,
            ObjectMapper json,
            @Value("${orders.delivery-postcode:}") String postcode,
            ShutdownSignal shutdown,
            Leader leader) {
        this.shutdown = shutdown;
        this.leader = leader;
        this.orders = orders;
        this.emails = emails;
        this.assembler = assembler;
        this.json = json;
        this.postcode = postcode == null ? "" : postcode.replaceAll("\\s+", "").toUpperCase();
    }

    @Scheduled(initialDelayString = "PT1M", fixedDelayString = "PT30M")
    public void lookUpOpenOrders() {
        lookUpWhere(order -> true);
    }

    /** The orders that have had mail since they were last looked up. */
    @Scheduled(initialDelayString = "PT2M", fixedDelayString = "PT1M")
    public void lookUpNewMail() {
        lookUpWhere(order -> {
            Instant tried = lastTried.get(order.getId());
            return tried == null || order.getLastEmailAt().isAfter(tried);
        });
    }

    private void lookUpWhere(Predicate<Order> wanted) {
        // Only the copy holding the lock looks parcels up; see Leader.
        if (postcode.isEmpty() || !leader.holds()) {
            return;
        }
        Instant since = Instant.now().minus(RECENT);
        int updated = 0;
        for (Order order : orders.findAll()) {
            // Each order can mean several lookups of up to 20 s; stop between orders on shutdown.
            if (shutdown.requested() || Thread.currentThread().isInterrupted()) {
                break;
            }
            if (!stillToCome(order) || order.getLastEmailAt() == null || order.getLastEmailAt().isBefore(since)
                    || !wanted.test(order)) {
                continue;
            }
            if (order.getLastEmailAt().equals(nothingMoreToSay.get(order.getId()))) {
                continue;
            }
            lastTried.put(order.getId(), Instant.now());
            List<CarrierParcel> parcels = new ArrayList<>();
            for (TrackingNumber barcode : barcodes(order.getId())) {
                CarrierParcel parcel = switch (barcode.carrier()) {
                    case "DHL" -> DhlParcel.lookUp(barcode.number(), postcode, this::askDhl);
                    case "PPL" -> PplParcel.lookUp(postcode, zip -> askPpl(barcode.number(), zip), this::jsonOrNull);
                    default -> lookUpAtPostnl(barcode.number());
                };
                if (parcel != null) {
                    parcels.add(parcel);
                }
            }
            // Nothing the carrier recognised: what an earlier lookup said is better than nothing.
            if (parcels.isEmpty()) {
                continue;
            }
            CarrierParcel all = CarrierParcel.combine(parcels);
            if (all.elsewhereAt() != null && all.elsewhereAt().isBefore(Instant.now().minus(SETTLING))) {
                nothingMoreToSay.put(order.getId(), order.getLastEmailAt());
            }
            order.setCarrierTracking(
                    all.from(), all.to(), all.window(), all.note(), all.deliveredAt(), all.atPickupPoint(), Instant.now());
            order.setCarrierSteps(stepsJson(all.steps()));
            orders.save(order);
            assembler.rebuild(order.getId());
            updated++;
        }
        if (updated > 0) {
            log.info("Looked up {} order(s) at the carriers", updated);
        }
    }

    /**
     * Whether the carrier may still have something to say. An email saying "delivered" does not
     * settle it — only the carrier's own word — so a parcel left at a pickup point keeps being
     * looked up until it is collected. The carrier's word settles it only once it has stood for a
     * while. An order the reader ticked off is still asked about: their tick stands whatever the
     * carrier says, but the carrier's steps and the time it arrived belong on the order's page.
     */
    private static boolean stillToCome(Order order) {
        return order.getDismissedAt() == null
                && order.getReplacedByOrderId() == null
                && (order.getCarrierDeliveredAt() == null
                        || order.getCarrierDeliveredAt().isAfter(Instant.now().minus(SETTLING)))
                && order.getStage() != Stage.RETURNED
                && order.getStage() != Stage.CANCELLED;
    }

    /** The order's parcels that a carrier here can be asked about. */
    private List<TrackingNumber> barcodes(Long orderId) {
        Set<TrackingNumber> found = new LinkedHashSet<>();
        for (ReceivedEmail email : emails.findByOrderIdOrderBySentAtAscIdAsc(orderId)) {
            for (TrackingNumber tracking : OrderAssembler.parseTracking(email.getTrackingNumbers())) {
                if (canBeAskedAbout(tracking)) {
                    found.add(tracking);
                }
            }
        }
        return new ArrayList<>(found);
    }

    /**
     * PostNL's barcodes, DHL's own Dutch parcel numbers and PPL's parcel numbers. DHL's other numbers
     * (an Express waybill of ten digits) belong to a different DHL, which the address asked here does
     * not know.
     */
    static boolean canBeAskedAbout(TrackingNumber tracking) {
        return !tracking.number().isEmpty()
                && ("PostNL".equals(tracking.carrier())
                        || "PPL".equals(tracking.carrier())
                        || ("DHL".equals(tracking.carrier()) && tracking.number().startsWith("JVGL")));
    }

    /** One parcel at PostNL, or null when the lookup failed or PostNL does not know it. */
    private CarrierParcel lookUpAtPostnl(String barcode) {
        URI address = URI.create("https://jouw.postnl.nl/track-and-trace/api/trackAndTrace/"
                + barcode + "-NL-" + postcode + "?language=en");
        try {
            HttpResponse<String> response = send(address);
            if (response.statusCode() != 200) {
                log.warn("PostNL answered {} for a parcel", response.statusCode());
                return null;
            }
            return PostnlParcel.read(json.readTree(response.body()), barcode);
        } catch (IOException | RuntimeException e) {
            log.warn("PostNL lookup failed: {}", e.toString());
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    /** One question to DHL's parcel tracking; "not found" is an answer, a failure is status -1. */
    private DhlParcel.Answer askDhl(String key) {
        URI address = URI.create(
                "https://api-gw.dhlparcel.nl/track-trace?key=" + URLEncoder.encode(key, StandardCharsets.UTF_8));
        try {
            HttpResponse<String> response = send(address);
            if (response.statusCode() != 200) {
                if (response.statusCode() != 404) {
                    log.warn("DHL answered {} for a parcel", response.statusCode());
                }
                return new DhlParcel.Answer(response.statusCode(), null);
            }
            return new DhlParcel.Answer(200, json.readTree(response.body()));
        } catch (IOException | RuntimeException e) {
            log.warn("DHL lookup failed: {}", e.toString());
            return new DhlParcel.Answer(-1, null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new DhlParcel.Answer(-1, null);
        }
    }

    /**
     * One question to PPL's tracking, asked the way PPL's own tracking page asks it. The page's key
     * is public (it ships in the page's settings file) and is read from there, so a new key PPL
     * puts on its page is picked up by itself: it is read again whenever PPL refuses the one held.
     *
     * @param zip the postcode to ask with, or "" for none
     */
    private PplParcel.Answer askPpl(String number, String zip) {
        try {
            String[] page = pplPage(false);
            if (page == null) {
                return new PplParcel.Answer(-1, null);
            }
            HttpResponse<String> response = sendPpl(page, number, zip);
            if (response.statusCode() == 401 || (response.statusCode() == 403 && !response.body().contains("ZIP"))) {
                page = pplPage(true);
                if (page == null) {
                    return new PplParcel.Answer(-1, null);
                }
                response = sendPpl(page, number, zip);
            }
            if (response.statusCode() != 200 && response.statusCode() != 403 && response.statusCode() != 404) {
                log.warn("PPL answered {} for a parcel", response.statusCode());
            }
            return new PplParcel.Answer(response.statusCode(), response.body());
        } catch (IOException | RuntimeException e) {
            log.warn("PPL lookup failed: {}", e.toString());
            return new PplParcel.Answer(-1, null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new PplParcel.Answer(-1, null);
        }
    }

    private HttpResponse<String> sendPpl(String[] page, String number, String zip)
            throws IOException, InterruptedException {
        String body = zip.isEmpty() ? "{}" : json.writeValueAsString(Map.of("zipCode", zip));
        HttpRequest request = HttpRequest.newBuilder(URI.create(
                        page[0] + "/TrackAndTrace/" + URLEncoder.encode(number, StandardCharsets.UTF_8)))
                .timeout(TIMEOUT)
                .header("User-Agent", "Mozilla/5.0")
                .header("Accept", "application/json")
                .header("Accept-Language", "en")
                .header("Content-Type", "application/json-patch+json")
                .header("dhl-api-key", page[1])
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    /** PPL's tracking address and key, as its page's settings file gives them; null when unreadable. */
    private String[] pplPage(boolean fresh) throws IOException, InterruptedException {
        String[] held = pplPage;
        if (held != null && !fresh) {
            return held;
        }
        HttpResponse<String> response = send(URI.create("https://www.ppl.cz/shipmenttrackingwidget/configuration.js"));
        String[] read = response.statusCode() == 200 ? pplSettings(response.body()) : null;
        if (read == null) {
            log.warn("PPL's tracking page settings could not be read ({})", response.statusCode());
            return null;
        }
        pplPage = read;
        return read;
    }

    /** The tracking address and key out of PPL's settings file, or null when either is missing. */
    static String[] pplSettings(String file) {
        Matcher address = PPL_ADDRESS.matcher(file);
        Matcher key = PPL_KEY.matcher(file);
        return address.find() && key.find() ? new String[] {address.group(1).replaceAll("/+$", ""), key.group(1)} : null;
    }

    /** The carrier's steps as the order keeps them; see {@code Order.carrierSteps}. */
    private String stepsJson(List<CarrierParcel.Step> steps) {
        return json.writeValueAsString(steps.stream()
                .map(step -> Map.of("at", step.at().toString(), "what", step.what()))
                .toList());
    }

    private JsonNode jsonOrNull(String body) {
        try {
            return body == null ? null : json.readTree(body);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private HttpResponse<String> send(URI address) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(address)
                .timeout(TIMEOUT)
                .header("User-Agent", "Mozilla/5.0")
                .header("Accept", "application/json")
                .GET()
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }
}

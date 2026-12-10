package work.osmosis.ordersapp.order;

import jakarta.annotation.PostConstruct;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import work.osmosis.ordersapp.domain.KnownSender;
import work.osmosis.ordersapp.domain.KnownSenderRepository;
import work.osmosis.ordersapp.extract.Senders;

/**
 * Hands the database's list of known senders to the rules: once before any mail is read, and again
 * every few minutes, so a row added in the database counts without a restart.
 */
@Component
public class KnownSenders {

    private static final Logger log = LoggerFactory.getLogger(KnownSenders.class);

    private final KnownSenderRepository senders;
    private int lastCount = -1;

    public KnownSenders(KnownSenderRepository senders) {
        this.senders = senders;
    }

    @PostConstruct
    void load() {
        reload();
    }

    @Scheduled(initialDelayString = "PT5M", fixedDelayString = "PT5M")
    public void reload() {
        Map<String, String> shops = new HashMap<>();
        Map<String, String> carriers = new HashMap<>();
        Set<String> never = new HashSet<>();
        int count = 0;
        for (KnownSender sender : senders.findAll()) {
            String domain = sender.getDomain() == null ? "" : sender.getDomain().strip().toLowerCase(Locale.ROOT);
            String name = sender.getName() == null || sender.getName().isBlank() ? domain : sender.getName().strip();
            if (domain.isEmpty()) {
                continue;
            }
            switch (sender.getKind() == null ? "" : sender.getKind().strip().toLowerCase(Locale.ROOT)) {
                case KnownSender.SHOP -> shops.put(domain, name);
                case KnownSender.CARRIER -> carriers.put(domain, name);
                case KnownSender.NEVER_AN_ORDER -> never.add(domain);
                default -> {
                    log.warn("Known sender {} has kind '{}', which is none of shop, carrier or never", domain, sender.getKind());
                    continue;
                }
            }
            count++;
        }
        Senders.use(shops, carriers, never);
        if (count != lastCount) {
            log.info("{} known senders: {} shops, {} carriers, {} never orders", count, shops.size(), carriers.size(), never.size());
            lastCount = count;
        }
    }
}

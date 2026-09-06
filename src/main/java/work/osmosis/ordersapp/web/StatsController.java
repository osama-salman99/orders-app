package work.osmosis.ordersapp.web;

import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import work.osmosis.ordersapp.domain.ReceivedEmail;
import work.osmosis.ordersapp.domain.ReceivedEmailRepository;

/**
 * How much mail has arrived and what became of it.
 *
 * <p>Small, but it is the only way to tell from outside whether forwarding is actually working —
 * without it, a filter that silently forwards nothing looks exactly like a quiet week.
 */
@RestController
public class StatsController {

    private final ReceivedEmailRepository repository;

    public StatsController(ReceivedEmailRepository repository) {
        this.repository = repository;
    }

    @GetMapping("/api/stats")
    public Map<String, Long> stats() {
        return Map.of(
                "total", repository.count(),
                "waiting", repository.countByStatus(ReceivedEmail.Status.NEW),
                "orders", repository.countByStatus(ReceivedEmail.Status.ORDER),
                "ignored", repository.countByStatus(ReceivedEmail.Status.IGNORED),
                "failed", repository.countByStatus(ReceivedEmail.Status.ERROR));
    }
}

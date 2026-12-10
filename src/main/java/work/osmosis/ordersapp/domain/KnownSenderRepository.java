package work.osmosis.ordersapp.domain;

import org.springframework.data.jpa.repository.JpaRepository;

public interface KnownSenderRepository extends JpaRepository<KnownSender, String> {
}

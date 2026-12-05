package work.osmosis.ordersapp.domain;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SenderAnswerRepository extends JpaRepository<SenderAnswer, Long> {

    Optional<SenderAnswer> findBySender(String sender);
}

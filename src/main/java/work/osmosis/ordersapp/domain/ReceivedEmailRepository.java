package work.osmosis.ordersapp.domain;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ReceivedEmailRepository extends JpaRepository<ReceivedEmail, Long> {

    Optional<ReceivedEmail> findByMessageId(String messageId);

    List<ReceivedEmail> findByStatusOrderByReceivedAtDesc(ReceivedEmail.Status status);

    long countByStatus(ReceivedEmail.Status status);

    /** Everything the current generation of the rules has not read yet — the replay queue. */
    List<ReceivedEmail> findByExtractorVersionLessThan(int version);
}

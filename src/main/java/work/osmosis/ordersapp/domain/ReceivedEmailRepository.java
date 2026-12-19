package work.osmosis.ordersapp.domain;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface ReceivedEmailRepository extends JpaRepository<ReceivedEmail, Long> {

    Optional<ReceivedEmail> findByMessageId(String messageId);

    /**
     * Whether any email filed under the Orders label was read as an order from this shop. The archive
     * keeps mail found outside the label in a folder of its own, which is what the path says here.
     */
    @Query("select count(e) > 0 from ReceivedEmail e where e.shopKey = :shopKey and e.status = :status"
            + " and (e.archivePath is null or e.archivePath not like 'outside/%')")
    boolean labelledMailFrom(
            @org.springframework.data.repository.query.Param("shopKey") String shopKey,
            @org.springframework.data.repository.query.Param("status") ReceivedEmail.Status status);

    /** Every email found outside the Orders label, oldest first. Never many. */
    @Query("select e from ReceivedEmail e where e.archivePath like 'outside/%' order by e.id asc")
    List<ReceivedEmail> foundOutside();

    /** Which archived files the database knows about, to spot any it has lost. */
    @Query("select e.archivePath from ReceivedEmail e where e.archivePath is not null")
    List<String> archivePaths();

    List<ReceivedEmail> findByStatusOrderByReceivedAtDesc(ReceivedEmail.Status status);

    /** Emails still counted under an order though they are not (or no longer) read as being about one. */
    List<ReceivedEmail> findByOrderIdIsNotNullAndStatusNot(ReceivedEmail.Status status);

    /** Everything the current generation of the rules has not read yet — the replay queue. */
    List<ReceivedEmail> findByExtractorVersionLessThan(int version);

    /** The replay queue, a batch at a time, so a full re-read never loads the archive into memory. */
    List<ReceivedEmail> findByExtractorVersionLessThanOrderByIdAsc(int version, org.springframework.data.domain.Pageable page);

    long countByExtractorVersionLessThan(int version);

    /** Every email that turned out to be about one order, oldest first — how an order is rebuilt. */
    List<ReceivedEmail> findByOrderIdOrderBySentAtAscIdAsc(Long orderId);

    /**
     * Every order's parcel numbers as stored on its emails, oldest email first: pairs of order id and
     * tracking text. One query for the whole list, without loading a single email body.
     */
    @Query("select e.orderId, e.trackingNumbers from ReceivedEmail e"
            + " where e.orderId is not null and e.trackingNumbers is not null"
            + " order by e.sentAt asc, e.id asc")
    List<Object[]> trackingNumbersByOrder();
}

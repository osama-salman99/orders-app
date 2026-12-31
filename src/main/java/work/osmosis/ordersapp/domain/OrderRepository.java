package work.osmosis.ordersapp.domain;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface OrderRepository extends JpaRepository<Order, Long> {

    /**
     * Every order, roughly in list order. The list itself is ranked by when each order last moved
     * (see {@code OrdersController.lastUpdateOf}), which needs the carrier's steps and the reader's
     * marks as well as the emails, so it is sorted again there.
     */
    @Query("select o from Order o order by o.sortDate asc, o.id asc")
    List<Order> timeline();

    /**
     * The orders this one was sent out to make up for.
     *
     * <p>A list rather than a single order, because one parcel can stand in for more than one: two
     * things lost out of the same delivery can perfectly well come back as a single replacement, and
     * refusing to record that would only mean the second one stayed on the list for ever.
     */
    List<Order> findByReplacedByOrderId(Long replacedByOrderId);

    /** The orders the page is asking the reader about. Rarely any, never many. */
    List<Order> findByInQuestionTrue();

    /** Every order that is standing in for an earlier one, for building both directions at once. */
    @Query("select o from Order o where o.replacedByOrderId is not null")
    List<Order> replacedOnes();

    /**
     * Every picture the orders refer to, newest order first.
     *
     * <p>Only the addresses, because the caller is deciding what still needs downloading and has no
     * use for the rest of the order. Newest first so that if a run is cut short, what was fetched is
     * what the reader is most likely to be looking at.
     *
     * <p>Not those of an order still waiting for the reader's yes: its email can be from anyone, and
     * fetching a picture tells whoever sent it that the mail was read here, and from which address.
     */
    @Query("select o.imageUrl from Order o where o.imageUrl is not null and o.inQuestion = false order by o.id desc")
    List<String> imageUrls();
}

package work.osmosis.ordersapp.domain;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface OrderRepository extends JpaRepository<Order, Long> {

    /**
     * The timeline, oldest first. The page is rendered in this order and scrolled to the bottom, so
     * the nearest arrival sits at the end and earlier orders are reached by scrolling up.
     */
    List<Order> findAllByOrderBySortDateAscIdAsc();
}

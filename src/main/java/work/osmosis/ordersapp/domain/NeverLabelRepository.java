package work.osmosis.ordersapp.domain;

import org.springframework.data.jpa.repository.JpaRepository;

public interface NeverLabelRepository extends JpaRepository<NeverLabel, String> {
}

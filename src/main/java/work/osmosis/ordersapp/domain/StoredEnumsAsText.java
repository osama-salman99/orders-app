package work.osmosis.ordersapp.domain;

import jakarta.annotation.PostConstruct;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.DependsOn;
import org.springframework.stereotype.Component;

/**
 * Lets the columns holding a stage or a status take any value, once.
 *
 * <p>When a field is a Java enum, Hibernate gives its column a check listing the only values the
 * database will accept. That is a quiet trap. The list is written when the table is first created
 * and is never revisited, so the day a new stage is added — "ready for pickup", say — the database
 * rejects every row carrying it while the code, the tests and any freshly created database all
 * agree it is perfectly valid. Nothing fails until the change meets the real data, and then every
 * affected email is set aside with a database error instead of a stage.
 *
 * <p>Widening the list on each new value would only postpone it. Dropping the check removes the
 * problem instead: the set of stages then lives in one place, the {@code Stage} enum, which is
 * where a reader would look for it. The values are already stored as their names, so no data is
 * rewritten, and the application has always been the thing that decides which names are meaningful.
 *
 * <p>Runs after the schema has been brought up to date and before anything reads mail, and does
 * nothing at all once the checks are gone. (On H2 the same trap was a column type, converted to
 * text by an earlier version of this class.)
 */
@Component
@DependsOn("entityManagerFactory")
public class StoredEnumsAsText {

    private static final Logger log = LoggerFactory.getLogger(StoredEnumsAsText.class);

    /** Every column that Hibernate pins to a fixed list of values. */
    private static final List<String[]> COLUMNS = List.of(
            new String[] {"customer_order", "stage"},
            new String[] {"received_email", "stage"},
            new String[] {"received_email", "status"});

    private final DataSource dataSource;

    public StoredEnumsAsText(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @PostConstruct
    void convert() {
        try (Connection connection = dataSource.getConnection()) {
            for (String[] column : COLUMNS) {
                String check = column[0] + "_" + column[1] + "_check";
                if (exists(connection, check)) {
                    try (Statement statement = connection.createStatement()) {
                        statement.execute("alter table " + column[0] + " drop constraint " + check);
                    }
                    log.info("{}.{} takes any value now, so a new one no longer needs a schema change",
                            column[0], column[1]);
                }
            }
        } catch (Exception e) {
            // Worth saying loudly, but not worth refusing to start over: with the check still in
            // place the service works for every value that already existed.
            log.error("Could not drop the checks on the stage and status columns; adding a new stage"
                    + " will fail until this is sorted out", e);
        }
    }

    private boolean exists(Connection connection, String check) throws Exception {
        String sql = "select 1 from information_schema.table_constraints"
                + " where table_schema = 'public' and constraint_name = ? and constraint_type = 'CHECK'";
        try (PreparedStatement query = connection.prepareStatement(sql)) {
            query.setString(1, check);
            try (ResultSet found = query.executeQuery()) {
                return found.next();
            }
        }
    }
}

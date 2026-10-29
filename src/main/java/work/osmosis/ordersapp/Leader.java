package work.osmosis.ordersapp;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Decides which of the two running copies reads the mail, tracks parcels and fetches pictures.
 *
 * <p>A deploy starts the new copy before the old one stops, so for a few seconds two copies share
 * the database. The timed jobs must not run in both: two readers would take in the same email
 * twice. So each job first asks this, and only the copy holding a PostgreSQL lock goes ahead. The
 * lock belongs to a connection of its own and lasts as long as that connection, so it passes to
 * the other copy by itself once the first one stops.
 */
@Component
public class Leader {

    private final String url;
    private final String user;
    private final String password;
    private Connection held;

    public Leader(
            @Value("${spring.datasource.url}") String url,
            @Value("${spring.datasource.username:}") String user,
            @Value("${spring.datasource.password:}") String password) {
        this.url = url;
        this.user = user;
        this.password = password;
    }

    /** True when this copy holds the lock, taking it if it is free. Any other database needs no lock. */
    public synchronized boolean holds() {
        if (!url.startsWith("jdbc:postgresql:")) {
            return true;
        }
        try {
            if (held != null && held.isValid(5)) {
                return true;
            }
            close();
            Connection connection = DriverManager.getConnection(url, user, password);
            try (Statement statement = connection.createStatement();
                    ResultSet result = statement.executeQuery("select pg_try_advisory_lock(hashtext('orders/jobs'))")) {
                if (result.next() && result.getBoolean(1)) {
                    held = connection;
                    return true;
                }
            }
            connection.close();
            return false;
        } catch (SQLException e) {
            close();
            return false;
        }
    }

    private void close() {
        if (held != null) {
            try {
                held.close();
            } catch (SQLException ignored) {
                // The lock goes with the connection either way.
            }
            held = null;
        }
    }
}

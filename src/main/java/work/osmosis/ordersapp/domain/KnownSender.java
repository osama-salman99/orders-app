package work.osmosis.ordersapp.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * A sender the rules are told about by name: a shop, a delivery company, or a sender whose mail is
 * never about a parcel.
 *
 * <p>The rules work without any of these: an unknown shop is named after its web address and its mail
 * is still read. A row only improves that: one shop that writes from several domains gets one name,
 * a small carrier's mail is joined to orders by its parcel number, and a sender with order-like mail
 * that never brings anything (a hosting invoice, a game shop) is left out. The list starts empty and
 * grows with the shops a mailbox actually sees; rows are added in the database.
 *
 * <p>{@code domain} is matched as an ending, so {@code example.com} covers {@code mail.example.com}
 * too, and the longest match wins.
 */
@Entity
@Table(name = "known_sender")
public class KnownSender {

    /** A shop; {@code name} is what the page calls it. */
    public static final String SHOP = "shop";
    /** A delivery company; {@code name} is what the page calls it. */
    public static final String CARRIER = "carrier";
    /** A sender whose mail is never an order, however much it reads like one; {@code name} is unused. */
    public static final String NEVER_AN_ORDER = "never";

    @Id
    @Column(length = 253)
    private String domain;

    @Column(length = 200)
    private String name;

    @Column(length = 20, nullable = false)
    private String kind;

    protected KnownSender() {
        // for JPA
    }

    public KnownSender(String domain, String name, String kind) {
        this.domain = domain;
        this.name = name;
        this.kind = kind;
    }

    public String getDomain() {
        return domain;
    }

    public String getName() {
        return name;
    }

    public String getKind() {
        return kind;
    }
}

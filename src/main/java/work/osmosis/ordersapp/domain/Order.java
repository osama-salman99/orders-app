package work.osmosis.ordersapp.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import work.osmosis.ordersapp.extract.Stage;

/**
 * One purchase, as assembled from every email that turned out to be about it.
 *
 * <p>Nothing here is authoritative on its own — every field is a conclusion drawn from the emails,
 * and can be drawn again. Rebuilding an order from its emails is always safe, and that is what
 * happens whenever the rules improve.
 *
 * <p>With one exception, and it is deliberate: {@link #markedDeliveredAt} is the only thing on an
 * order that no email can say. It is the reader's own word that the parcel arrived, which matters
 * because a great many shops never send the email that would say so. Rebuilding must therefore
 * leave it alone.
 */
@Entity
@Table(name = "customer_order", indexes = {@Index(name = "idx_order_sort", columnList = "sortDate")})
public class Order {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Stable identifier for the shop; half of an order number's meaning. */
    @Column(length = 120)
    private String shopKey;

    @Column(length = 200)
    private String shopName;

    /** The shop's own reference, when one was ever stated. Shown to the user as the order's name. */
    @Column(length = 60)
    private String orderNumber;

    @Column(length = 40)
    private String total;

    /** The earliest day it is expected, and the latest when the shop promised a window instead. */
    private LocalDate expectedFrom;

    private LocalDate expectedTo;

    /**
     * What the timeline is ordered by. Normally the expected delivery day; for an order that never
     * named one, the day of its most recent email, so it still lands somewhere sensible rather than
     * falling off the page.
     */
    private LocalDate sortDate;

    // Plain text on purpose, not the database's own list-of-values type: see StoredEnumsAsText for
    // why letting the database hold the list of stages breaks the day a stage is added.
    @Enumerated(EnumType.STRING)
    @Column(length = 30, columnDefinition = "varchar(30)")
    private Stage stage = Stage.UNKNOWN;

    /**
     * True when the delivery day was inferred from the email's own date rather than stated.
     *
     * <p>Spelled out with a default for the same reason as {@code ReceivedEmail.fromCarrier}: a
     * column that can never be empty cannot be added to a table that already has rows unless it says
     * what those rows should get.
     */
    @Column(nullable = false, columnDefinition = "boolean default false")
    private boolean deliveryDateAssumed;

    private Instant firstEmailAt;

    private Instant lastEmailAt;

    @Column(nullable = false, columnDefinition = "integer default 0")
    private int emailCount;

    /**
     * When the reader said this had arrived, if they ever did.
     *
     * <p>Nullable on purpose, and not a plain {@code boolean}: "never marked" and "marked at some
     * point" are genuinely different, and the moment it happened is worth keeping. Being nullable
     * also means the column can be added to a table that already has rows without a default, which
     * a primitive could not — see {@code ReceivedEmail.fromCarrier} for what that costs.
     */
    private Instant markedDeliveredAt;

    /** The subject of the email that best describes the order — usually the confirmation. */
    @Column(length = 500)
    private String title;

    public Long getId() {
        return id;
    }

    public String getShopKey() {
        return shopKey;
    }

    public void setShopKey(String shopKey) {
        this.shopKey = shopKey;
    }

    public String getShopName() {
        return shopName;
    }

    public void setShopName(String shopName) {
        this.shopName = shopName;
    }

    public String getOrderNumber() {
        return orderNumber;
    }

    public void setOrderNumber(String orderNumber) {
        this.orderNumber = orderNumber;
    }

    public String getTotal() {
        return total;
    }

    public void setTotal(String total) {
        this.total = total;
    }

    public LocalDate getExpectedFrom() {
        return expectedFrom;
    }

    public void setExpectedFrom(LocalDate expectedFrom) {
        this.expectedFrom = expectedFrom;
    }

    public LocalDate getExpectedTo() {
        return expectedTo;
    }

    public void setExpectedTo(LocalDate expectedTo) {
        this.expectedTo = expectedTo;
    }

    public LocalDate getSortDate() {
        return sortDate;
    }

    public void setSortDate(LocalDate sortDate) {
        this.sortDate = sortDate;
    }

    public Stage getStage() {
        return stage;
    }

    public void setStage(Stage stage) {
        this.stage = stage;
    }

    public boolean isDeliveryDateAssumed() {
        return deliveryDateAssumed;
    }

    public void setDeliveryDateAssumed(boolean deliveryDateAssumed) {
        this.deliveryDateAssumed = deliveryDateAssumed;
    }

    public Instant getFirstEmailAt() {
        return firstEmailAt;
    }

    public void setFirstEmailAt(Instant firstEmailAt) {
        this.firstEmailAt = firstEmailAt;
    }

    public Instant getLastEmailAt() {
        return lastEmailAt;
    }

    public void setLastEmailAt(Instant lastEmailAt) {
        this.lastEmailAt = lastEmailAt;
    }

    public int getEmailCount() {
        return emailCount;
    }

    public void setEmailCount(int emailCount) {
        this.emailCount = emailCount;
    }

    public Instant getMarkedDeliveredAt() {
        return markedDeliveredAt;
    }

    public void setMarkedDeliveredAt(Instant markedDeliveredAt) {
        this.markedDeliveredAt = markedDeliveredAt;
    }

    /** True once this has arrived: either a shop said so, or the reader did. */
    public boolean isDelivered() {
        return markedDeliveredAt != null || (stage != null && stage.finished());
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }
}

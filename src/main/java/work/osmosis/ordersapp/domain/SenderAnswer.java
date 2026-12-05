package work.osmosis.ordersapp.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * What the reader said about a sender whose mail was found outside the Orders label: its mail is
 * about orders, or it is not.
 *
 * <p>A yes is kept for the whole site ({@code site:acme-electronics.example}), because a shop writes from several
 * addresses. A no is kept for the one address ({@code from:receipts@example.com}), because a site
 * that sends receipts for meals from one address may send a real parcel's mail from another.
 */
@Entity
@Table(name = "sender_answer", indexes = @Index(name = "idx_sender_answer_sender", columnList = "sender", unique = true))
public class SenderAnswer {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(length = 400, nullable = false)
    private String sender;

    @Column(nullable = false, columnDefinition = "boolean default false")
    private boolean sendsOrders;

    private Instant answeredAt;

    protected SenderAnswer() {
        // for JPA
    }

    public SenderAnswer(String sender, boolean sendsOrders, Instant answeredAt) {
        this.sender = sender;
        this.sendsOrders = sendsOrders;
        this.answeredAt = answeredAt;
    }

    public Long getId() {
        return id;
    }

    public String getSender() {
        return sender;
    }

    public boolean isSendsOrders() {
        return sendsOrders;
    }

    public void setSendsOrders(boolean sendsOrders) {
        this.sendsOrders = sendsOrders;
    }

    public void setAnsweredAt(Instant answeredAt) {
        this.answeredAt = answeredAt;
    }
}

package work.osmosis.ordersapp.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * A Gmail label whose mail is never opened when the mailbox is searched outside the Orders label:
 * mail under it, or under any label nested below it, stays unread whatever its subject says.
 *
 * <p>An order can be filed under almost any label, so the labels to stay out of are named rather than
 * the ones to look in. Private areas belong here (work, the bank, health, government), and so does
 * travel: a ticket or a booking is "ordered" and "confirmed" in the same words as a parcel and never
 * arrives at the door. The list starts empty; rows are added in the database, one label name each,
 * written as Gmail shows it ({@code Private/Example}).
 */
@Entity
@Table(name = "never_label")
public class NeverLabel {

    @Id
    @Column(length = 400)
    private String name;

    protected NeverLabel() {
        // for JPA
    }

    public NeverLabel(String name) {
        this.name = name;
    }

    public String getName() {
        return name;
    }
}

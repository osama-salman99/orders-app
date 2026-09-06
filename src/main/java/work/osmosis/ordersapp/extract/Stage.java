package work.osmosis.ordersapp.extract;

/**
 * How far along an order is, as far as the last email about it said.
 *
 * <p>The order matters: emails arrive out of sequence often enough (a carrier's "on its way"
 * overtaking the shop's "we've packed it") that the furthest stage anything has claimed is a better
 * answer than the newest one. {@link #rank()} is what makes that comparison possible.
 */
public enum Stage {
    /** Nothing said either way — the email was about the order but not about its progress. */
    UNKNOWN(0, "Ordered"),
    ORDERED(1, "Ordered"),
    /** Paid for and being picked, but not yet handed to a carrier. */
    PROCESSING(2, "Being prepared"),
    SHIPPED(3, "On its way"),
    OUT_FOR_DELIVERY(4, "Out for delivery"),
    DELIVERED(5, "Delivered"),
    /** Terminal and unusual, so these outrank delivery: they are the last word on the order. */
    RETURNED(6, "Returned"),
    CANCELLED(7, "Cancelled");

    private final int rank;
    private final String label;

    Stage(int rank, String label) {
        this.rank = rank;
        this.label = label;
    }

    public int rank() {
        return rank;
    }

    /** What to show a person. */
    public String label() {
        return label;
    }

    /** True once the order has stopped moving, whether it arrived, went back, or never happened. */
    public boolean finished() {
        return this == DELIVERED || this == RETURNED || this == CANCELLED;
    }
}

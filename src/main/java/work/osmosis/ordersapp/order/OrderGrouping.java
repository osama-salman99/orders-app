package work.osmosis.ordersapp.order;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import work.osmosis.ordersapp.domain.OrderClaim;
import work.osmosis.ordersapp.domain.ReceivedEmail;
import work.osmosis.ordersapp.extract.Senders;
import work.osmosis.ordersapp.extract.Stage;
import work.osmosis.ordersapp.extract.StageRules;
import work.osmosis.ordersapp.extract.TrackingNumber;

/**
 * Decides which emails are about the same order, from the emails and nothing else.
 *
 * <p>The answer is a pure function of the mail: the same emails always give the same orders,
 * whichever of them was taken in first and however many times they have been read. It has no memory
 * on purpose. It used to file each email against the orders as they stood that minute, so what an
 * order looked like depended on its history: a number an email was once thought to carry went on
 * holding two orders together after the rules stopped reading it, and reading the whole archive
 * again gave other orders than the ones on the page. Now every change starts from nothing and files
 * all the mail in the order it was sent; {@link OrderAssembler} then makes the database match.
 *
 * <p>Nothing is keyed on a single field. Every email states whatever it can about which order it
 * belongs to — see {@link OrderClaim} — and emails that share any statement are the same order.
 * Because that is a transitive relation, an email can come along that joins two orders previously
 * thought separate: a carrier's notice quoting two tracking numbers does exactly it.
 *
 * <p>Plenty of mail states nothing at all: "Your parcel has reached the carrier", with no number and
 * no parcel. Such a follow-up is about a purchase the shop has already written about, so it is given
 * to the shop's order it fits best and does not begin a new one. Beginning one is the worse mistake:
 * nothing can ever finish an order made of a passing remark, so it waits on the page for ever beside
 * the real one. Only a purchase, a till receipt, or news with no recent order to go to starts an order.
 *
 * <p>What the reader marked and what a carrier's tracking page answered play no part here. They say
 * how an order is doing, never which emails it is made of.
 */
final class OrderGrouping {

    /** The order the mail was sent in. The last two only settle a tie, and the same way every time. */
    static final Comparator<ReceivedEmail> AS_SENT = Comparator
            .comparing(OrderGrouping::sentAt, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(ReceivedEmail::getReceivedAt, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(ReceivedEmail::getMessageId, Comparator.nullsLast(Comparator.naturalOrder()));

    /** A subject that says the email is an invoice. */
    private static final Pattern AN_INVOICE =
            Pattern.compile("\\b(?:invoice|factuur)\\b", Pattern.CASE_INSENSITIVE);

    /** How long after an order began a follow-up that names nothing may still be about it. */
    private static final Duration RECENT = Duration.ofDays(30);

    /** The same for an order still not finished: a pre-order can be months on its way. */
    private static final Duration LONG_UNDER_WAY = Duration.ofDays(90);

    /** A second email about a delivery comes within this. */
    private static final Duration JUST_DELIVERED = Duration.ofDays(1);

    /** The rest of an order that comes in parts follows its first part within this. */
    private static final Duration NEXT_PART = Duration.ofDays(7);

    /** One order: its emails as sent, and everything they claim between them. */
    static final class Group {
        private final List<ReceivedEmail> emails = new ArrayList<>();
        private final Set<String> claims = new LinkedHashSet<>();

        List<ReceivedEmail> emails() {
            return emails;
        }

        Set<String> claims() {
            return claims;
        }

        private String shopKey() {
            return shopEmail(emails).getShopKey();
        }

        private boolean hasNumber() {
            return firstOrderNumber(emails) != null;
        }

        private boolean hasParcel() {
            return claims.stream().anyMatch(claim -> claim.startsWith("track:"));
        }

        /**
         * Known to be something that was bought: it has the shop's number, or an email that placed it.
         * Many a small shop's confirmation has no number in it.
         */
        private boolean isAPurchase() {
            return hasNumber() || emails.stream()
                    .anyMatch(email -> email.getStage() == Stage.ORDERED && !isAnInvoice(email));
        }

        private Stage stage() {
            return stageFrom(emails);
        }

        private Instant began() {
            return sentAt(emails.get(0));
        }

        /** Begun no longer than this before the moment given. */
        private boolean beganWithin(Duration before, Instant sent) {
            return began() != null && !began().isBefore(sent.minus(before)) && !began().isAfter(sent);
        }

        /** Whether an email from no longer than this before the moment given said it was delivered. */
        private boolean deliveredWithin(Duration before, Instant sent) {
            return stage() == Stage.DELIVERED && emails.stream()
                    .anyMatch(email -> email.getStage() == Stage.DELIVERED && sentAt(email) != null
                            && !sentAt(email).isBefore(sent.minus(before)));
        }
    }

    private final Set<Group> groups = new LinkedHashSet<>();
    private final Map<String, Group> byClaim = new LinkedHashMap<>();
    /** Which orders quietly mentioned a code, by the shop and the code; see {@link #thatMentioned}. */
    private final Map<String, Set<ReceivedEmail>> mentions = new HashMap<>();
    private final Map<ReceivedEmail, Group> groupOf = new IdentityHashMap<>();
    private final Map<Long, Set<String>> codes;

    private OrderGrouping(Map<Long, Set<String>> codes) {
        this.codes = codes;
    }

    /**
     * Every order the emails make up, the one begun first at the front.
     *
     * @param emails all emails read as being about an order, in any order
     * @param codes the codes each email mentioned without labelling them, by the email's id
     */
    static List<Group> of(Collection<ReceivedEmail> emails, Map<Long, Set<String>> codes) {
        OrderGrouping grouping = new OrderGrouping(codes);
        List<ReceivedEmail> asSent = emails.stream().sorted(AS_SENT).toList();
        List<ReceivedEmail> boughtAtTheDoor = new ArrayList<>();
        for (ReceivedEmail email : asSent) {
            if (grouping.file(email)) {
                boughtAtTheDoor.add(email);
            }
        }
        // The shop's "delivered" may be sent after the extra's own mail, so those get a second look.
        for (ReceivedEmail email : boughtAtTheDoor) {
            Group own = grouping.groupOf.get(email);
            Group delivery = grouping.theDeliveryThisWasBoughtAt(email, Set.of(own));
            if (delivery != null) {
                grouping.join(Set.of(own, delivery));
            }
        }
        return grouping.groups.stream()
                .sorted(Comparator.comparing((Group group) -> group.emails.get(0), AS_SENT))
                .toList();
    }

    /** @return whether this was bought at the door and the delivery it was bought at is yet to be found */
    private boolean file(ReceivedEmail email) {
        Set<String> wanted = claimsOf(email);
        Set<String> lookFor = new LinkedHashSet<>(wanted);
        lookFor.addAll(alsoAnswersTo(email));
        Set<Group> matched = new LinkedHashSet<>();
        for (String claim : lookFor) {
            if (byClaim.containsKey(claim)) {
                matched.add(byClaim.get(claim));
            }
        }
        matched.addAll(thatMentioned(email));
        matched.addAll(sharingTheCarriersReference(email));
        Group home = null;
        if (matched.isEmpty()) {
            boolean saysNothing = wanted.stream().allMatch(claim -> claim.startsWith("solo:"))
                    && !StageRules.isATillReceipt(email.getSubject(), email.getBodyText());
            home = openOrderOfTheShop(email);
            if (home == null && saysNothing) {
                home = theOrderJustPlaced(email);
            }
            if (home == null && saysNothing) {
                home = theOrderUnderWay(email);
            }
            if (home == null && wanted.stream().noneMatch(claim -> claim.startsWith("order:"))) {
                home = theReturnJustRegistered(email, wanted);
            }
            if (home == null) {
                home = theOrderThisInvoiceIsFor(email, wanted, saysNothing);
            }
            if (home == null && !saysNothing) {
                home = theOrderConfirmedWithoutANumber(email);
            }
        }
        if (home == null) {
            home = theOrderWaitingForThisParcel(email, wanted, matched);
        }
        boolean boughtAtTheDoor = false;
        if (home == null && isBoughtAtTheDoor(email)) {
            home = theDeliveryThisWasBoughtAt(email, matched);
            boughtAtTheDoor = home == null;
        }
        if (home != null) {
            matched.add(home);
        }

        Group target;
        if (matched.isEmpty()) {
            target = new Group();
            groups.add(target);
        } else {
            target = join(matched);
        }
        target.emails.add(email);
        groupOf.put(email, target);
        for (String claim : wanted) {
            target.claims.add(claim);
            byClaim.put(claim, target);
        }
        if (!email.isFromCarrier() && email.getShopKey() != null) {
            for (String code : codesOf(email)) {
                mentions.computeIfAbsent(email.getShopKey() + " " + code, key -> new LinkedHashSet<>()).add(email);
            }
        }
        return boughtAtTheDoor;
    }

    /** Makes one order of several: the one begun first takes in the rest. */
    private Group join(Set<Group> several) {
        Group target = several.stream()
                .min(Comparator.comparing((Group group) -> group.emails.get(0), AS_SENT))
                .orElseThrow();
        for (Group other : several) {
            if (other == target) {
                continue;
            }
            target.emails.addAll(other.emails);
            other.emails.forEach(email -> groupOf.put(email, target));
            target.claims.addAll(other.claims);
            other.claims.forEach(claim -> byClaim.put(claim, target));
            groups.remove(other);
        }
        target.emails.sort(AS_SENT);
        return target;
    }

    /** Everything this email says about which order it is. */
    private static Set<String> claimsOf(ReceivedEmail email) {
        Set<String> result = new LinkedHashSet<>();
        for (TrackingNumber tracking : OrderAssembler.parseTracking(email.getTrackingNumbers())) {
            result.add("track:" + tracking.number());
        }
        // A carrier's reference is claimed under the carrier's own name, and a shop's under the
        // shop's. Keeping the two apart is the point: the carrier does not say which shop it is
        // delivering for, so its number can never be allowed to match a shop's number of the same
        // digits. What it can and should match is the carrier's own other messages about the same
        // parcel, and that is worth having — DPD announces a consignment, promises a time slot for
        // it the next morning and quotes the same reference both times, and without this those sat
        // on the page as two separate half-known parcels. Where a carrier reuses the shop's own
        // long number, sharingTheCarriersReference finds the shop's order without this claim.
        for (String number : numbersOf(email)) {
            result.add("order:" + email.getShopKey() + ":" + number);
        }
        if (result.isEmpty()) {
            // Nothing to tie this to anything else. It still deserves to be an order of its own —
            // plenty of confirmations state neither a number nor a parcel — so it gets an identity
            // only it can ever hold.
            result.add("solo:" + email.getId());
        }
        return result;
    }

    /**
     * The claims this email should <em>find</em> without holding them itself.
     *
     * <p>An email that merely mentions a code looks for an order that states the same number
     * plainly. It does not claim the code itself, because a code it never labelled is not something
     * it is entitled to speak for.
     *
     * <p>bol is the case in hand: its confirmation says "Bestelnummer: X123Y45Z67" and its shipping
     * notice ends with the same string alone under a satisfaction survey. Before this they were two
     * orders sitting next to each other.
     */
    private Set<String> alsoAnswersTo(ReceivedEmail email) {
        Set<String> result = new LinkedHashSet<>();
        if (!email.isFromCarrier()) {
            for (String code : codesOf(email)) {
                result.add("order:" + email.getShopKey() + ":" + code);
            }
        }
        return result;
    }

    /**
     * The orders a delivery company's reference is the same as, though it is filed under the
     * carrier's name.
     *
     * <p>A carrier's reference is kept apart from shops' numbers in {@link #claimsOf}, because the
     * carrier never says whose parcel it is. But some carriers simply reuse a number the shop already
     * gave: Budbee's "Order nummer" is the parcel number bol quoted in its own pick-up email, and a
     * carrier may as well quote the shop's order number. When the very same long reference turns up
     * on both sides it is one parcel, and the two belong together whichever email came first.
     *
     * <p>Only references of eight characters or more with a digit in them are matched across: a short
     * number is too easily the same by chance. A shop's number is matched only against a carrier's,
     * never against another shop's.
     */
    private Set<Group> sharingTheCarriersReference(ReceivedEmail email) {
        Set<Group> result = new LinkedHashSet<>();
        if (email.getShopKey() == null) {
            return result;
        }
        Set<String> numbers = new LinkedHashSet<>(numbersOf(email));
        if (!email.isFromCarrier()) {
            OrderAssembler.parseTracking(email.getTrackingNumbers()).forEach(tracking -> numbers.add(tracking.number()));
        }
        for (String number : numbers) {
            if (number.length() < 8 || number.chars().noneMatch(Character::isDigit)) {
                continue;
            }
            byClaim.forEach((claim, group) -> {
                if (!claim.endsWith(":" + number)
                        || (!claim.equals("track:" + number) && !claim.startsWith("order:"))) {
                    return;
                }
                String key = claim.startsWith("order:")
                        ? claim.substring("order:".length(), claim.length() - number.length() - 1)
                        : null;
                boolean carriersSide = key != null && Senders.isCarrierKey(key);
                // A carrier's reference may meet a parcel number or any order number; a shop's
                // numbers may only meet a carrier's reference.
                if (email.isFromCarrier() ? (key == null || !key.equals(email.getShopKey())) : carriersSide) {
                    result.add(group);
                }
            });
        }
        return result;
    }

    /**
     * The other half of the same question, for when the messages were sent the other way round.
     *
     * <p>{@link #alsoAnswersTo} only works if the email stating the number plainly came first. When
     * the shipping notice comes first it is filed knowing nothing, so the confirmation that follows
     * has to go looking: it asks whether any earlier email of this shop quietly mentioned the number
     * it states, and joins that email's order if one did.
     *
     * <p>Only labelled numbers are ever used to search. A code is never matched against another
     * code, which is what keeps a constant printed in every one of a shop's emails from joining
     * them all together, which would weld every takeaway order of one shop into one.
     */
    private Set<Group> thatMentioned(ReceivedEmail email) {
        Set<Group> result = new LinkedHashSet<>();
        if (!email.isFromCarrier() && email.getShopKey() != null) {
            for (String number : numbersOf(email)) {
                mentions.getOrDefault(email.getShopKey() + " " + number, Set.of())
                        .forEach(earlier -> result.add(groupOf.get(earlier)));
            }
        }
        return result;
    }

    /**
     * The order a shipping service's notice is most likely about, when it shares nothing with any.
     *
     * <p>Sendcloud and MyParcel send a shop's "ready to ship" under their own reference, not the
     * shop's: a shop's order 1234-1234567 came back as "Jouw order B23456", with a
     * tracking number no other email had mentioned. Nothing ties the two together except that it is
     * the same shop, days apart, and the shop's order has no parcel yet. So that is the rule: the
     * latest unfinished order of that shop from the last 30 days that is still waiting for a tracking
     * number. A second parcel of a shop already being tracked stays an order of its own.
     */
    private Group openOrderOfTheShop(ReceivedEmail email) {
        String shop = Senders.compact(email.getShopName());
        if (!Senders.sendsForShops(email.getSenderAddress()) || sentAt(email) == null || shop.isEmpty()) {
            return null;
        }
        return groups.stream()
                .filter(order -> !order.stage().finished())
                .filter(order -> order.beganWithin(Duration.ofDays(30), sentAt(email)))
                .filter(order -> shop.equals(Senders.compact(shopEmail(order.emails).getShopName()))
                        || shop.equals(Senders.compact(labelOf(order.shopKey()))))
                .filter(order -> !order.hasParcel())
                .max(Comparator.comparing(Group::began))
                .orElse(null);
    }

    /**
     * The order a shop's numberless follow-up is about, when it comes straight after one.
     *
     * <p>Many shops send a second note minutes after the confirmation — "Thank you for your order!",
     * "Your package is shipping tomorrow" — that names neither the order nor a parcel. On its own it
     * became an order of its own, a blank twin of the real one next to it. So it joins the shop's
     * order with a number that began in the three hours before it, the latest if there are several:
     * a second purchase minutes after the first gets its own note, right after its own confirmation.
     * News that a parcel has left or arrived is no such note; {@link #theOrderUnderWay} places that.
     */
    private Group theOrderJustPlaced(ReceivedEmail email) {
        if (email.getStage() != null && email.getStage().rank() > Stage.PROCESSING.rank()) {
            return null;
        }
        return latest(ordersOfTheShop(email, order -> order.hasNumber()
                && order.beganWithin(Duration.ofHours(3), sentAt(email))));
    }

    /**
     * The other half of a return the shop confirmed in two emails at once.
     *
     * <p>IKEA confirms a return with "IKEA order return confirmation", which names no order and no
     * parcel, and a minute or two later sends "Your return has been registered" with only the
     * PostNL label for it. Each became a return of its own, so one return showed twice. Such a
     * return email joins the shop's return begun within ten minutes of it when one of the two has
     * the parcel and the other has not, neither names an order, and there is exactly one.
     */
    private Group theReturnJustRegistered(ReceivedEmail email, Set<String> wanted) {
        if (email.getStage() != Stage.RETURNED) {
            return null;
        }
        boolean bringsAParcel = wanted.stream().anyMatch(claim -> claim.startsWith("track:"));
        return theOneOrderOfTheShop(email, order -> !order.hasNumber()
                && order.stage() == Stage.RETURNED
                && order.beganWithin(Duration.ofMinutes(10), sentAt(email))
                && bringsAParcel != order.hasParcel());
    }

    /**
     * The order a shop's follow-up is about, when it names neither the order nor a parcel.
     *
     * <p>Some shops write "Your order is on its way", "Your order was delivered" or, in their own
     * words, "An update on your parcel: it reached the carrier safely" with nothing in them that says
     * which order. The candidates are the shop's purchases and parcels begun in the 30 days before
     * it, or, when there are none, those begun in the 90 days before and still not finished. What the
     * email says decides among them:
     *
     * <ul>
     *   <li>On its way, in any sense: an order not finished yet, and rather one for which this is the
     *       next step than one that is further back or has heard it already. The latest, if several
     *       fit. Failing those, the one delivered in the week before, because an order can come in
     *       parts and a shop's mail can trail the carrier's.
     *   <li>Delivered: the order out for delivery or waiting at a pickup point, or the one said to be
     *       delivered that same day, or else the only one under way. A wrong guess here would hide an
     *       order that is still coming, and an email on its own that says "delivered" is not waiting
     *       for anything.
     *   <li>Cancelled: the only one that has not left the shop, for the same reason.
     *   <li>Nothing the rules can read: the latest one not finished yet, or else the latest. It changes
     *       nothing about the order, so the choice costs nothing. With a price or items in it, it may be
     *       a purchase the rules did not recognise, and stays on its own.
     * </ul>
     */
    private Group theOrderUnderWay(ReceivedEmail email) {
        Stage said = email.getStage() == null ? Stage.UNKNOWN : email.getStage();
        Instant sent = sentAt(email);
        List<Group> known = ordersOfTheShop(email, order -> order.beganWithin(LONG_UNDER_WAY, sent)
                && (order.isAPurchase() || order.hasParcel()));
        List<Group> begunLately = known.stream().filter(order -> order.beganWithin(RECENT, sent)).toList();
        List<Group> recent = begunLately.isEmpty() ? unfinished(known) : begunLately;
        List<Group> open = unfinished(recent);
        if (isMoving(said)) {
            return firstOf(
                    open.stream().filter(order -> order.stage().rank() < said.rank())
                            .max(Comparator.comparing((Group order) -> order.stage().rank())
                                    .thenComparing(order -> order.emails.get(0), AS_SENT))
                            .orElse(null),
                    latest(open),
                    latest(deliveredWithin(NEXT_PART, sent, recent)));
        }
        if (said == Stage.DELIVERED) {
            List<Group> arriving = open.stream()
                    .filter(order -> order.stage() == Stage.OUT_FOR_DELIVERY
                            || order.stage() == Stage.READY_FOR_PICKUP)
                    .toList();
            if (arriving.size() > 1) {
                return null;
            }
            return firstOf(only(arriving),
                    latest(deliveredWithin(JUST_DELIVERED, sent, recent)),
                    only(open),
                    latest(deliveredWithin(NEXT_PART, sent, recent)));
        }
        if (said == Stage.CANCELLED) {
            return only(open.stream().filter(order -> order.stage().rank() < Stage.SHIPPED.rank()).toList());
        }
        if (said == Stage.UNKNOWN && isBlank(email.getTotal()) && isBlank(email.getItemSummary())) {
            return firstOf(latest(open), latest(recent));
        }
        return null;
    }

    private static List<Group> unfinished(List<Group> orders) {
        return orders.stream().filter(order -> !order.stage().finished()).toList();
    }

    private static List<Group> deliveredWithin(Duration before, Instant sent, List<Group> orders) {
        return orders.stream().filter(order -> order.deliveredWithin(before, sent)).toList();
    }

    /**
     * The order a shop's email is about when the email has a number and the confirmation had none.
     *
     * <p>A small shop may confirm with "Thank you for your order" and nothing more, and put the number
     * only in the mail that says the parcel has left. The two share nothing, so the purchase would show
     * twice. News that is not itself a purchase joins the shop's latest order begun in the 30 days
     * before that was confirmed without a number, has no parcel and is not finished.
     */
    private Group theOrderConfirmedWithoutANumber(ReceivedEmail email) {
        Stage said = email.getStage();
        if (!isMoving(said) && said != Stage.DELIVERED && said != Stage.CANCELLED
                || StageRules.isATillReceipt(email.getSubject(), email.getBodyText())
                || isBoughtAtTheDoor(email)) {
            return null;
        }
        return latest(ordersOfTheShop(email, order -> order.beganWithin(RECENT, sentAt(email))
                && order.isAPurchase() && !order.hasNumber() && !order.hasParcel()
                && !order.stage().finished()));
    }

    /**
     * The order a shop's shipping notice is about, when it brings the parcel and leaves out the
     * order. The shop may have sent it itself or through a shipping service.
     *
     * <p>A shop may confirm an order under its number and then have MyParcel send "Track &amp; Trace"
     * with the PostNL barcode and no order number at all. The barcode ties that mail to PostNL's
     * messages about the parcel, and nothing ties either to the purchase: one purchase stands on the
     * page twice, once as an order that never moved and once as a parcel from nowhere. So such a notice
     * joins the shop's order that was still waiting for a parcel when it was sent: begun in the 30
     * days before, known to be a purchase, with no parcel of its own yet and not finished by then. The
     * latest, if several are waiting: the next notice then goes to the other.
     *
     * <p>Unlike the joins above, this one is also tried when the parcel already has company, because
     * the carrier's mail about it may well have come first. That company may only be the carrier's:
     * a parcel that some shop's mail has already spoken for is left alone.
     */
    private Group theOrderWaitingForThisParcel(ReceivedEmail email, Set<String> wanted, Set<Group> matched) {
        boolean bringsAParcel = wanted.stream().anyMatch(claim -> claim.startsWith("track:"));
        boolean namesAnOrder = wanted.stream().anyMatch(claim -> claim.startsWith("order:"));
        boolean spokenFor = matched.stream()
                .flatMap(order -> order.emails.stream())
                .anyMatch(other -> !other.isFromCarrier());
        if (!isMoving(email.getStage()) || !bringsAParcel || namesAnOrder || spokenFor) {
            return null;
        }
        return latest(ordersOfTheShop(email, order -> !matched.contains(order)
                && order.isAPurchase()
                && order.beganWithin(RECENT, sentAt(email))
                && !order.hasParcel()
                && !order.stage().finished()));
    }

    private static boolean isBoughtAtTheDoor(ReceivedEmail email) {
        return !email.isFromCarrier() && StageRules.boughtAtTheDoor(email.getBodyText());
    }

    /**
     * The order whose delivery this extra was bought at.
     *
     * <p>A delivery crew may sell small extras at the door. The shop's three emails about one (a
     * payment request, the receipt, a till invoice under a new order number) share nothing with the
     * order being delivered, so the delivery and its extra would show as two orders on the day it
     * came. An email saying it was bought during the delivery joins the shop's one order
     * that was out for delivery or delivered from a day before it to a few hours after; the other
     * two follow through the invoice number they share with it. Two such orders: it stays apart.
     * The shop's own "delivered" email may mention the extra too, which is harmless: it is already there.
     */
    private Group theDeliveryThisWasBoughtAt(ReceivedEmail email, Set<Group> own) {
        // The extra's own paperwork (its till invoice reads as delivered) is not the delivery.
        return theOneOrderOfTheShop(email, order -> !own.contains(order) && order.emails.stream()
                .anyMatch(other -> (other.getStage() == Stage.OUT_FOR_DELIVERY || other.getStage() == Stage.DELIVERED)
                        && sentAt(other) != null
                        && !sentAt(other).isBefore(sentAt(email).minus(Duration.ofHours(24)))
                        && !sentAt(other).isAfter(sentAt(email).plus(Duration.ofHours(6)))));
    }

    /**
     * The order an invoice is the paperwork for, when the invoice states only its own number.
     *
     * <p>A shop's "This is your invoice #…" may be a copy of the invoice the reader asked for. It
     * gives the invoice's number, which no other email carries, and says nothing about the order.
     * It would be a second order beside the real one: no items, no price, no delivery day,
     * and nothing that could ever finish it. So an invoice that brings no news and no parcel joins
     * the shop's order begun in the 30 days before it, whatever stage that order is in, because an
     * invoice comes as readily after the delivery as before. With several, it goes to the one of the
     * same amount, or else the latest.
     *
     * <p>An invoice worded as "the invoice for your order …" reads as an order being placed. When it
     * states a number, that is the order's own, so it either found its order already or is a purchase
     * of its own. When it states none at all, it is paperwork like the other.
     */
    private Group theOrderThisInvoiceIsFor(ReceivedEmail email, Set<String> wanted, boolean saysNothing) {
        if (!isAnInvoice(email) || !saysNothing && email.getStage() != Stage.UNKNOWN
                || wanted.stream().anyMatch(claim -> claim.startsWith("track:"))) {
            return null;
        }
        // An order some email has said something about. One made of nothing but an earlier invoice is
        // not it, or a monthly bill would chain every month onto the last.
        List<Group> recent = ordersOfTheShop(email, order -> order.isAPurchase()
                && order.stage() != Stage.UNKNOWN
                && order.beganWithin(RECENT, sentAt(email)));
        return firstOf(
                latest(recent.stream().filter(order -> !isBlank(email.getTotal()) && order.emails.stream()
                        .anyMatch(other -> email.getTotal().equals(other.getTotal()))).toList()),
                latest(recent));
    }

    private static boolean isAnInvoice(ReceivedEmail email) {
        return email.getSubject() != null && AN_INVOICE.matcher(email.getSubject()).find();
    }

    private static boolean isBlank(String text) {
        return text == null || text.isBlank();
    }

    /** The shop's order that fits, when exactly one does. */
    private Group theOneOrderOfTheShop(ReceivedEmail email, Predicate<Group> fits) {
        return only(ordersOfTheShop(email, fits));
    }

    /**
     * The orders of the shop that sent this email which fit. None for a carrier: it names no shop. A
     * shipping service writes under a key of its own, so any email of the order may be the one that
     * shares it.
     */
    private List<Group> ordersOfTheShop(ReceivedEmail email, Predicate<Group> fits) {
        if (email.isFromCarrier() || email.getShopKey() == null || sentAt(email) == null) {
            return List.of();
        }
        return groups.stream()
                .filter(order -> order.emails.stream().anyMatch(other -> !other.isFromCarrier()
                        && email.getShopKey().equals(other.getShopKey())))
                .filter(fits)
                .toList();
    }

    private static Group only(List<Group> orders) {
        return orders.size() == 1 ? orders.get(0) : null;
    }

    private static Group latest(List<Group> orders) {
        return orders.stream().max(Comparator.comparing((Group order) -> order.emails.get(0), AS_SENT)).orElse(null);
    }

    private static Group firstOf(Group... choices) {
        return Arrays.stream(choices).filter(Objects::nonNull).findFirst().orElse(null);
    }

    /** On its way to the reader in some sense, and not there yet. */
    private static boolean isMoving(Stage said) {
        return said == Stage.PROCESSING || said == Stage.SHIPPED || said == Stage.OUT_FOR_DELIVERY
                || said == Stage.READY_FOR_PICKUP;
    }

    private Set<String> codesOf(ReceivedEmail email) {
        return codes.getOrDefault(email.getId(), Set.of());
    }

    private static Set<String> numbersOf(ReceivedEmail email) {
        String stored = email.getOrderNumbers();
        return stored == null || stored.isBlank()
                ? Set.of()
                : Arrays.stream(stored.split(" ")).collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /** When it was sent, or failing that when it got here. Never the present moment, which changes. */
    static Instant sentAt(ReceivedEmail email) {
        return email.getSentAt() != null ? email.getSentAt() : email.getReceivedAt();
    }

    /**
     * The email that says whose order this is. The shop is whoever sold the thing: carriers deliver
     * for shops they never name, so their mail is only asked when there is nothing else.
     */
    static ReceivedEmail shopEmail(List<ReceivedEmail> asSent) {
        return asSent.stream().filter(email -> !email.isFromCarrier()).findFirst().orElse(asSent.get(0));
    }

    /** "examplegadgets" out of "examplegadgets.example". */
    private static String labelOf(String shopKey) {
        if (shopKey == null) {
            return null;
        }
        int dot = shopKey.indexOf('.');
        return dot > 0 ? shopKey.substring(0, dot) : shopKey;
    }

    /**
     * How far along the order is, from its emails read in the order they arrived.
     *
     * <p>This used to be the furthest stage any email had claimed, which is wrong twice over: an
     * order delivered and then sent back stayed "Delivered" for ever, and one wrongly-read email
     * anywhere in a long correspondence outranked every correct one after it.
     *
     * <p>Reading them in arrival order fixes both, with one qualification. Mail about a parcel
     * genuinely arrives out of sequence — a carrier's "on its way" regularly overtakes the shop's
     * "we've packed it" — so an ordinary update only ever moves an order forwards. A final word is
     * different: cancelled, returned and delivered are all the shop closing the matter, so the
     * latest of those is taken as said, and nothing that was already in flight undoes it.
     */
    static Stage stageFrom(List<ReceivedEmail> oldestFirst) {
        Stage current = Stage.UNKNOWN;
        for (ReceivedEmail email : oldestFirst) {
            current = advance(current, email.getStage());
        }
        return current;
    }

    /**
     * Where an order stands after one more email, given where it stood before. The single step of
     * {@link #stageFrom}, on its own so the order page can say what each email changed by the very
     * same rule that decided the order's state.
     */
    static Stage advance(Stage current, Stage said) {
        if (said == null || said == Stage.UNKNOWN) {
            return current;
        }
        if (said.finished()) {
            return said;
        }
        // "Waiting at the pickup point" after "delivered" is the carrier correcting itself: PostNL
        // and the shop both call a parcel dropped at a PostNL point delivered, and only the later
        // mail says it still has to be collected. Collection itself comes as a new "delivered".
        if (current == Stage.DELIVERED && said == Stage.READY_FOR_PICKUP) {
            return said;
        }
        return !current.finished() && said.rank() > current.rank() ? said : current;
    }

    /**
     * The shop's own reference, preferring the earliest email that stated one: the confirmation is
     * the message a person would recognise the number from, and later mail sometimes quotes a
     * different internal reference alongside it.
     */
    static String firstOrderNumber(List<ReceivedEmail> belonging) {
        for (ReceivedEmail email : belonging) {
            if (!email.isFromCarrier() && !numbersOf(email).isEmpty()) {
                return numbersOf(email).iterator().next();
            }
        }
        return null;
    }
}

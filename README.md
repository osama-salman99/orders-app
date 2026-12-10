# orders-app

Order emails, forwarded to `orders@email.example.test`, collected and read.

Gmail forwards anything labelled *Orders* to that address. A Cloudflare Email Worker posts the raw
message to `POST /ingest-email` on this service, which keeps the bytes verbatim and then works out
what the message says: which retailer, which order, which parcel, and when it is expected.

The home page is a timeline of orders ranked by when each last moved (an email, a carrier step, or
the owner ticking it off), with the newest at the bottom by today; each order still coming says when
it arrives. Scroll up for older ones.

## Why the raw message is kept forever

Retailer mail has no standard shape and the rules that read it will be wrong about some of it. Every
message is archived exactly as received under `data/archive/`, and every row records which generation
of the rules last read it. Improving the rules is therefore not a fresh start: the new rules are
replayed over everything already collected. Nothing downstream is precious, and none of it has to be
right first time.

## Why Gmail's labelling is not trusted

Some mail that reaches this service will not be an order — a filter that catches order confirmations
also catches newsletters about ordering. Deciding what is an order is part of this service's job, not
something inherited from the sender's filters.

## Why the label is not the only way in

A label is a decision about a sender, and it can be the wrong one. A shop first met through a
warranty claim was filed under customer support, and the email saying its parcel had shipped went
there too, so the parcel never showed up here. The mailbox is therefore also searched for mail
outside the label whose subject talks about an order or a parcel, or which says inside what only
an order says, such as "order number", "bezorgadres" or "thank you for your order"
(`orders.gmail.wider-query`). The second half is for the shop nobody has seen before, whose
confirmation may be headed "Thank you!" and nothing else.

Most of what that finds is not an order, so it is handled with care:

- Mail under a label that has nothing to do with shopping (`orders.gmail.never-labels`: jobs, the
  bank, government, health, travel) is never opened; neither are replies or mail from a person.
- What is taken in is archived under `data/archive/outside/`, which is how it stays known as mail
  the reader never filed as an order.
- An order made only of such mail, from a sender nothing vouches for, is shown under "Is this an
  order?" with two answers. Yes vouches for the sender's whole site from then on; no removes the
  order and keeps that address's mail out. Both are remembered in the `sender_answer` table.
- A sender needs no answer when the rules name it as a shop or carrier, or when mail from the same
  shop already sits under the label. Mail filed under the label later becomes ordinary label mail.

## Running it

| | |
|---|---|
| Public URL | https://orders.example.test |
| Port | 8250 (actuator on 8251, both 127.0.0.1 only) |
| Jars on the VPS | `/opt/orders-app/app-a.jar` and `app-b.jar`, one per copy |
| Systemd units | `orders-app@a` and `orders-app@b` (copy b on ports 8255/8256); a deploy switches between them |
| Data | the VPS's PostgreSQL (database `orders_app`); mail archive and pictures in `./data` |

Environment: `ORDERS_INGEST_TOKEN` (shared secret the worker sends as `X-Ingest-Token`),
`ORDERS_SELF_ADDRESSES` (the forwarder's own addresses, so a hand-forwarded message can be unwrapped
back to the retailer that really sent it), and `SSO_SIGNING_KEY` for the shared login wall.

Everything is behind single sign-on except `/ingest-email`, which a worker cannot sign in to and
which is guarded by the shared secret instead.

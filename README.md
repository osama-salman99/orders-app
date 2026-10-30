# orders-app

Order emails, forwarded to `orders@email.example.test`, collected and read.

Gmail forwards anything labelled *Orders* to that address. A Cloudflare Email Worker posts the raw
message to `POST /ingest-email` on this service, which keeps the bytes verbatim and then works out
what the message says: which retailer, which order, which parcel, and when it is expected.

The home page is a timeline of orders ordered by expected delivery, with the nearest arrival at the
bottom — scroll up for what has already come.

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

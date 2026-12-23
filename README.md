# orders-app

Order emails collected and read: one timeline of everything bought, from the confirmation to the
parcel at the door.

The mail comes in two ways. The service reads it straight from Gmail (the *Orders* label, plus a
careful search outside it, below), and it also takes mail posted to `POST /ingest-email`: a Cloudflare
Email Worker (in [`worker/`](worker/)) posts every message sent to an address such as
`orders@mail.example.com`. Either way the bytes are kept verbatim, and then the service works out
what the message says: which retailer, which order, which parcel, and when it is expected.

The home page is a timeline split by a Today line. Above it, orders that are over, ranked by when each
last moved (an email, a carrier step, or the owner ticking it off), with the newest just above today.
Below it, every order that has not arrived yet, under the day it is due: late ones first, then the
soonest, and those with no date at the end. Scroll up for older ones.

## What it does

- Reads order mail from Gmail every minute, and takes forwarded mail from an email worker.
- Works out the shop, the order, the items and their pictures, the parcels and when each is expected.
- Keeps a carrier's mail with the shop's order when the carrier quotes the same long reference as the shop
  (Budbee's order number is bol's parcel number), whichever email arrives first.
- Follows parcels with the carriers' tracking every 30 minutes.
- Shows one timeline of orders; asks "Is this an order?" about mail from unknown senders found outside the label.

## How it works

A Spring Boot service (Java 25) with a plain web page. Every message is kept verbatim on disk, and what was
read from it is stored in PostgreSQL, so improved reading rules can be replayed over all past mail. Gmail is
read through its API with your own Google sign-in; the optional Cloudflare Email Worker in `worker/` (Node.js)
posts forwarded mail in. Every login is checked with the sign-in service (osmosis-auth).

## Why the raw message is kept forever

Retailer mail has no standard shape and the rules that read it will be wrong about some of it. Every
message is archived exactly as received under `data/archive/`, and every row records which generation
of the rules last read it. Improving the rules is therefore not a fresh start: the new rules are
replayed over everything already collected. Nothing downstream is precious, and none of it has to be
right first time.

Which emails make up one order is worked out from all the mail each time, in the order it was sent, and
never from how the orders stood before. The same mail always gives the same orders.

A shop's follow-up often names neither the order nor the parcel ("an update on your parcel"). It is given to
the shop's recent order it fits best instead of starting an order of its own beside it, which nothing could
ever finish. It stands alone only when a wrong guess could hide an order still coming: a "delivered" or
"cancelled" that could be about several.

## Why Gmail's labelling is not trusted

Some mail that reaches this service will not be an order — a filter that catches order confirmations
also catches newsletters about ordering. Deciding what is an order is part of this service's job, not
something inherited from the sender's filters.

## Why the label is not the only way in

A label is a decision about a sender, and it can be the wrong one. A shop first met through a
warranty claim gets filed under customer support, and the email saying its parcel has shipped goes
there too, so read by label alone the parcel never shows up here. The mailbox is therefore also searched for mail
outside the label whose subject talks about an order or a parcel, or which says inside what only
an order says, such as "order number", "bezorgadres" or "thank you for your order"
(`orders.gmail.wider-query`). The second half is for the shop nobody has seen before, whose
confirmation may be headed "Thank you!" and nothing else.

Most of what that finds is not an order, so it is handled with care:

- Mail under a label that has nothing to do with shopping (the `never_label` table: work, the
  bank, government, health, travel) is never opened, nor anything nested below such a label; neither
  are replies or mail from a person. The table starts empty: add your private labels before giving
  the service a Gmail sign-in.
- What is taken in is archived under `data/archive/outside/`, which is how it stays known as mail
  the reader never filed as an order.
- An order made only of such mail, from a sender nothing vouches for, is shown under "Is this an
  order?" with two answers. Yes vouches for the sender's whole site from then on; no removes the
  order and keeps that address's mail out. Both are remembered in the `sender_answer` table.
- A sender needs no answer when the rules name it as a shop or carrier (the big Dutch carriers are
  built in; shops and other carriers are rows in the `known_sender` table), or when mail from the
  same shop already sits under the label. Mail filed under the label later becomes ordinary label mail.

## Known senders

The rules read mail from any shop; the `known_sender` table only makes them better. Each row is a
domain ending (`example.com` also covers `mail.example.com`), a name and a kind:

| kind | What it does |
|---|---|
| `shop` | One name for a shop that writes from several domains, and its mail counts as order mail wherever it is filed. |
| `carrier` | A delivery company besides PostNL, DHL, UPS, DPD and Budbee: its mail is joined to orders by parcel number. |
| `never` | A sender whose mail is never an order, however much it reads like one (hosting invoices, game shops). |

```sql
INSERT INTO known_sender (domain, name, kind) VALUES ('example-shop.com', 'Example Shop', 'shop');
INSERT INTO never_label (name) VALUES ('Private/Example');
```

The service reads both tables again within a few minutes.

## Running it

You need Java 25 and PostgreSQL. Clone with `git clone --recurse-submodules` (auth-core and version-core), then:

```bash
./gradlew clean build --parallel
java -jar build/libs/orders-app-1.0.0.jar
```

with the settings below in the environment. Signing in needs osmosis-auth running too; its README shows how to
run the sign-in and the apps on one machine. The email worker is optional and has its own README in `worker/`.

| | |
|---|---|
| Port | 8250 (actuator on 8251, both 127.0.0.1 only); `SERVER_PORT` and `MANAGEMENT_SERVER_PORT` change them |
| Data | PostgreSQL (database `orders_app`, tables made on start); mail archive and pictures in `./data` |
| Sign-in | the shared single sign-on (auth-core): `BASE_DOMAIN`; the sign-in service vouches for every login, so the app holds no sign-in key |

Settings, all environment variables:

| Setting | What it does |
|---|---|
| `ORDERS_APP_DB_PASSWORD` | The database password. |
| `ORDERS_TIME_ZONE` | The reader's time zone, such as `Europe/Paris`; the server's own zone without it. |
| `ORDERS_INGEST_TOKEN` | Shared secret the worker sends as `X-Ingest-Token`. Unset, `/ingest-email` takes no mail at all. |
| `ORDERS_GMAIL_CLIENT_ID`, `ORDERS_GMAIL_CLIENT_SECRET`, `ORDERS_GMAIL_REFRESH_TOKEN` | A Google sign-in with Gmail read access. Unset, the service reads only forwarded mail. |
| `ORDERS_GMAIL_QUERY` | Which mail is order mail; `label:Orders` by default. |
| `ORDERS_SELF_ADDRESSES` | The forwarder's own addresses, so a hand-forwarded message can be unwrapped back to the retailer that really sent it. |
| `ORDERS_DELIVERY_POSTCODE` | The delivery postcode, which PostNL's and PPL's tracking ask for. |
| `ORDERS_ARCHIVE_DIR` | Where the verbatim mail is kept; `./data/archive` by default. Keep it: the rules are replayed over it. |
| `ORDERS_IMAGE_DIR` | Local copies of product pictures; `./data/images` by default. Safe to delete. |
| `OSMOSIS_AUTH_URL` | Optional: where the sign-in page is, when not at `https://auth.<domain>/`. |

The database is expected at `localhost:5432/orders_app` with the user `orders_app`; `SPRING_DATASOURCE_URL`
and `SPRING_DATASOURCE_USERNAME` point it elsewhere.

Everything is behind single sign-on except `/ingest-email`, which a worker cannot sign in to and
which is guarded by the shared secret instead.

A deploy can run two copies side by side (ports set per copy) that share the database, and switch
the proxy between them; the actuator's health on the management port says when a copy is ready.

## Licence

MIT, see LICENSE.

# orders-email: the Cloudflare Email Worker

Passes every email sent to one address, raw and unread, to this service: a `POST` of the whole
message to `/ingest-email` with a shared secret in the `X-Ingest-Token` header. There is no mail
server and no mailbox: Cloudflare receives the mail, this worker hands it on, and the service decides
what it is. It is only needed for mail that is forwarded; reading Gmail directly needs no worker.

## Settings

| Setting | Where | What it does |
|---|---|---|
| `INGEST_URL` | `wrangler.toml` | Where every email is sent: `https://orders.<your domain>/ingest-email`. The value in the file is an example; change it. |
| `INGEST_TOKEN` | a Worker secret | Sent as `X-Ingest-Token`. Exactly the service's `ORDERS_INGEST_TOKEN`. Any long random string (`openssl rand -hex 32`). |

While either is missing the worker sends nothing and logs `not forwarded`.

## Deploying

You need Node.js, a Cloudflare account, and your domain's DNS on Cloudflare with **Email Routing**
turned on (for the domain or a subdomain such as `mail.example.com`).

```bash
npx wrangler login                       # opens a browser to sign in to Cloudflare
# edit INGEST_URL in wrangler.toml, then:
npx wrangler deploy
npx wrangler secret put INGEST_TOKEN     # paste the token when asked
```

Then, in Email Routing, add a rule for an address such as `orders@mail.example.com` with the action
**Send to a Worker** and choose `orders-email`. Forward your order mail to that address (a Gmail
filter can do it).

## Checking it

- `npm test` (or `node --test`) runs `worker.test.mjs`: the email arrives byte for byte with the
  token, nothing is sent while a setting is missing, and a refused delivery does not crash the
  worker. No Cloudflare account is needed.
- After deploying, send an email to the address. `npx wrangler tail` shows the worker's log; a
  refused delivery shows up as `ingest failed:` with the service's status code.
- The service answers 503 while its `ORDERS_INGEST_TOKEN` is unset, 401 for a wrong token and 200
  once the email was taken in.

The worker does not try again: if the service is down, the email is lost from the worker's point of
view. The raw bytes are sent, never the message decoded as text, which would mangle an email in
another character set (the first test checks this).

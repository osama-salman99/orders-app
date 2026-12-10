// Cloudflare Email Worker: hands every email it receives, raw and unread, to one service.
//
// It does not look at the message; the service it posts to decides what the email is. Nor does it
// name an address: which address reaches this worker is set by an Email Routing rule, so changing
// the address needs no code change.
//
// Settings:
//   INGEST_URL    where to POST each email (a plain variable, in wrangler.toml)
//   INGEST_TOKEN  sent as X-Ingest-Token; must equal the service's INGEST_TOKEN (a Worker secret)
export default {
  async email(message, env) {
    if (!env.INGEST_URL || !env.INGEST_TOKEN) {
      console.log("not forwarded: INGEST_URL or INGEST_TOKEN is not set");
      return;
    }
    // The raw bytes, not text: decoding as UTF-8 would mangle a message in another character set.
    const raw = await new Response(message.raw).arrayBuffer();
    const res = await fetch(env.INGEST_URL, {
      method: "POST",
      headers: { "X-Ingest-Token": env.INGEST_TOKEN, "Content-Type": "message/rfc822" },
      body: raw,
    });
    if (!res.ok) console.log("ingest failed:", res.status, await res.text());
  },
};

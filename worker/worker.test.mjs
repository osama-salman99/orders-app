// Run with: node --test
// Checks what the worker sends, without Cloudflare: fetch is replaced by a fake that records the call.
import { test } from "node:test";
import assert from "node:assert/strict";
import worker from "./worker.js";

function fakeMessage(bytes) {
  return { raw: new Response(bytes).body };
}

function recordFetch(status = 200) {
  const calls = [];
  globalThis.fetch = async (url, init) => {
    calls.push({ url, init });
    return new Response(status === 200 ? "ok" : "unauthorized", { status });
  };
  return calls;
}

test("posts the raw email, byte for byte, with the token", async () => {
  const calls = recordFetch();
  // Latin-1 bytes that are not valid UTF-8: they must arrive unchanged.
  const bytes = new Uint8Array([...new TextEncoder().encode("Subject: test\r\n\r\ncaf"), 0xe9]);
  await worker.email(fakeMessage(bytes), {
    INGEST_URL: "https://orders.example.com/ingest-email",
    INGEST_TOKEN: "test-token",
  });
  assert.equal(calls.length, 1);
  assert.equal(calls[0].url, "https://orders.example.com/ingest-email");
  assert.equal(calls[0].init.method, "POST");
  assert.equal(calls[0].init.headers["X-Ingest-Token"], "test-token");
  assert.equal(calls[0].init.headers["Content-Type"], "message/rfc822");
  assert.deepEqual(new Uint8Array(calls[0].init.body), bytes);
});

test("sends nothing while a setting is missing", async () => {
  const calls = recordFetch();
  await worker.email(fakeMessage("x"), { INGEST_URL: "https://orders.example.com/ingest-email" });
  await worker.email(fakeMessage("x"), { INGEST_TOKEN: "test-token" });
  assert.equal(calls.length, 0);
});

test("a refused delivery is logged, not thrown", async () => {
  recordFetch(401);
  await worker.email(fakeMessage("x"), {
    INGEST_URL: "https://orders.example.com/ingest-email",
    INGEST_TOKEN: "wrong",
  });
});

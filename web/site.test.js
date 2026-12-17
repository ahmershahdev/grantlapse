import test from "node:test";
import assert from "node:assert/strict";
import { once } from "node:events";
import { createSite } from "./site.js";

async function fixture(t, options = {}) {
  const site = createSite({ origin: "https://docs.example.test", ...options });
  site.listen(0, "127.0.0.1");
  await once(site, "listening");
  t.after(() => new Promise((done) => site.close(done)));
  return (path, init) =>
    fetch("http://127.0.0.1:" + site.address().port + path, init);
}

test("HTML uses a fresh nonce and canonical metadata for each route", async (t) => {
  const get = await fixture(t);
  const nonces = new Set();
  for (const path of ["/", "/guide", "/guide"]) {
    const res = await get(path);
    const html = await res.text();
    const nonce = html.match(/nonce="([^"]+)"/)[1];
    nonces.add(nonce);
    assert.ok(
      res.headers
        .get("Content-Security-Policy")
        .includes("'nonce-" + nonce + "'"),
    );
    assert.equal(res.headers.get("Cache-Control"), "no-store");
    assert.ok(html.includes('href="https://docs.example.test' + path + '"'));
    const data = JSON.parse(html.match(/<script[^>]*>(.*?)<\/script>/s)[1]);
    assert.equal(
      data["@graph"].some((item) => item["@type"] === "BreadcrumbList"),
      path === "/guide",
    );
  }
  assert.equal(nonces.size, 3);
});

test("public assets are immutable and support conditional requests", async (t) => {
  const get = await fixture(t);
  const body = await (await get("/")).text();
  for (const path of new Set(body.match(/\/assets\/[a-f0-9]{64}\/[\w.]+/g))) {
    const file = await get(path);
    assert.equal(file.status, 200);
    assert.match(file.headers.get("Cache-Control"), /immutable/);
    const fresh = await get(path, {
      headers: { "If-None-Match": file.headers.get("ETag") },
    });
    assert.equal(fresh.status, 304);
  }
  assert.equal((await get("/assets/missing/site.css")).status, 404);
});

test("crawler documents share the configured public origin", async (t) => {
  const get = await fixture(t);
  for (const route of [
    "robots.txt",
    "sitemap.xml",
    "llms.txt",
    "llms-full.txt",
  ]) {
    const doc = await get("/" + route);
    assert.equal(doc.status, 200);
    assert.match(await doc.text(), /https:\/\/docs\.example\.test\//);
  }
});

test("only reads are allowed and concurrent requests share the IP limit", async (t) => {
  let time = 0;
  const get = await fixture(t, { limit: 3, now: () => time });
  assert.equal((await get("/", { method: "POST" })).status, 405);
  assert.equal(await (await get("/", { method: "HEAD" })).text(), "");
  const burst = await Promise.all(
    [1, 2, 3].map((i) =>
      get("/", { headers: { "X-Forwarded-For": "10.0.0." + i } }),
    ),
  );
  assert.deepEqual(burst.map((r) => r.status).sort(), [200, 429, 429]);
  time = 60_000;
  assert.equal((await get("/missing")).status, 404);
});
test("the browser guide and full text document describe the same access workflow", async (t) => {
  const get = await fixture(t);
  const html = await (await get("/guide")).text();
  const fullText = await (await get("/llms-full.txt")).text();
  for (const label of [
    "Confirm the request",
    "Approve the grant",
    "End access",
    "spec.emergency",
  ]) {
    assert.ok(html.includes(label));
    assert.ok(fullText.includes(label));
  }
});

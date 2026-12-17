import test from "node:test";
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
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
    assert.ok(
      html.includes(
        'rel="describedby" href="https://docs.example.test/llms.txt"',
      ),
    );
    const data = JSON.parse(html.match(/<script[^>]*>(.*?)<\/script>/s)[1]);
    assert.equal(
      data["@graph"].some((item) => item["@type"] === "BreadcrumbList"),
      path === "/guide",
    );
  }
  assert.equal(nonces.size, 3);
});

test("dashboard proxy rejects cross-origin and unauthenticated access and forwards only the bearer", async (t) => {
  const calls = [];
  const get = await fixture(t, {
    dashboard: {
      authority: "https://id.example.test",
      clientId: "grantlapse",
      operatorOrigin: "https://operator.example.test",
      fetcher: async (url, init) => {
        calls.push({
          url: url.href,
          method: init.method,
          headers: init.headers,
        });
        return new Response(JSON.stringify({ username: "fixture" }), {
          status: 200,
        });
      },
    },
  });
  assert.equal((await get("/v1/dashboard")).status, 401);
  assert.equal(
    (
      await get("/v1/dashboard", {
        headers: {
          Authorization: "Bearer fixture",
          Origin: "https://foreign.example.test",
        },
      })
    ).status,
    403,
  );
  const response = await get("/v1/dashboard", {
    headers: { Authorization: "Bearer fixture", Cookie: "session=fixture" },
  });
  assert.equal(response.status, 200);
  assert.equal(response.headers.get("Cache-Control"), "no-store");
  assert.deepEqual(calls, [
    {
      url: "https://operator.example.test/v1/dashboard",
      method: "GET",
      headers: { Authorization: "Bearer fixture" },
    },
  ]);
  assert.equal(
    (await get("/admission/accessrequests", { method: "POST" })).status,
    405,
  );
});

test("pages and crawler documents default to the GrantLapse domain", async (t) => {
  const get = await fixture(t, { origin: undefined });
  const origin = "https://grantlapse.ahmershah.dev";
  for (const path of ["/", "/guide"]) {
    const html = await (await get(path)).text();
    assert.ok(html.includes(`rel="canonical" href="${origin}${path}"`));
    assert.ok(html.includes(`property="og:url" content="${origin}${path}"`));
    const graph = JSON.parse(html.match(/<script[^>]*>(.*?)<\/script>/s)[1])[
      "@graph"
    ];
    assert.equal(
      graph.find((item) => item["@type"] === "WebSite").url,
      origin + "/",
    );
    if (path === "/guide") {
      const crumbs = graph.find((item) => item["@type"] === "BreadcrumbList");
      assert.deepEqual(
        crumbs.itemListElement.map((item) => item.item),
        [origin + "/", origin + path],
      );
    }
  }
  const robots = await (await get("/robots.txt")).text();
  assert.ok(robots.split("\n").includes("Sitemap: " + origin + "/sitemap.xml"));
  const sitemap = await (await get("/sitemap.xml")).text();
  assert.deepEqual(
    [...sitemap.matchAll(/<loc>([^<]+)<\/loc>/g)].map((match) => match[1]),
    [origin + "/", origin + "/guide"],
  );
  for (const path of ["/llms.txt", "/llms-full.txt"]) {
    assert.ok((await (await get(path)).text()).includes(origin + "/guide"));
  }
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

test("unknown pages are branded 404s with no indexing or reflected path", async (t) => {
  const get = await fixture(t);
  const result = await get("/missing/%3Cscript%3E");
  const html = await result.text();
  assert.equal(result.status, 404);
  assert.match(result.headers.get("Content-Type"), /^text\/html/);
  assert.equal(result.headers.get("Cache-Control"), "no-store");
  assert.match(result.headers.get("X-Robots-Tag"), /noindex/);
  assert.ok(html.includes("Page not found"));
  assert.ok(html.includes('href="/"'));
  assert.ok(!html.includes("%3Cscript%3E"));
  assert.ok(!html.includes('rel="canonical"'));
});

test("maintainer website and email are published on the public pages", async (t) => {
  const get = await fixture(t);
  const html = await (await get("/")).text();
  assert.ok(html.includes('href="https://ahmershah.dev"'));
  assert.ok(html.includes('href="mailto:support@ahmershah.dev"'));
  assert.ok(
    (await (await get("/llms-full.txt")).text()).includes(
      "support@ahmershah.dev",
    ),
  );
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

test("crawler documents revalidate against content changes", async (t) => {
  const first = await fixture(t);
  const changed = await fixture(t, { origin: "https://other.example.test" });
  for (const route of [
    "/robots.txt",
    "/sitemap.xml",
    "/llms.txt",
    "/llms-full.txt",
  ]) {
    const original = await first(route);
    const tag = original.headers.get("ETag");
    assert.ok(tag);
    assert.equal(
      (await first(route, { headers: { "If-None-Match": `W/${tag}` } })).status,
      304,
    );
    const revised = await changed(route, { headers: { "If-None-Match": tag } });
    assert.equal(revised.status, 200);
    assert.notEqual(revised.headers.get("ETag"), tag);
    assert.match(await revised.text(), /https:\/\/other\.example\.test\//);
  }
});

test("versioned worker revalidates without caching page nonces", async (t) => {
  const get = await fixture(t);
  const worker = await get("/service-worker.js");
  const workerBody = await worker.text();
  assert.equal(worker.headers.get("Cache-Control"), "no-cache");
  assert.match(workerBody, /grantlapse-offline-[a-f0-9]{64}/);
  assert.match(workerBody, /"\/offline"/);
  const route = "/service-worker.js";
  const tag = worker.headers.get("ETag");
  assert.ok(tag);
  const unchanged = await get(route, {
    headers: { "If-None-Match": `"old", W/${tag}` },
  });
  assert.equal(unchanged.status, 304);
  assert.equal(await unchanged.text(), "");
  assert.equal(
    (await get(route, { headers: { "If-None-Match": '"old"' } })).status,
    200,
  );
  const page = await get("/offline");
  assert.equal(page.headers.get("Cache-Control"), "no-store");
  assert.match(page.headers.get("X-Robots-Tag"), /noindex/);
  assert.match(
    page.headers.get("Content-Security-Policy"),
    /worker-src 'self'/,
  );
  assert.match(await page.text(), /data-offline="true"/);
  assert.equal((await get("/health", { method: "HEAD" })).status, 204);
  assert.equal(
    (
      await get("/health", {
        method: "POST",
        headers: { Origin: "https://elsewhere.test" },
      })
    ).status,
    405,
  );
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

test("the global quota rejects bursts and a backward clock jump cannot reset it", async (t) => {
  let time = 62000;
  const get = await fixture(t, { limit: 100, totalLimit: 3, now: () => time });
  const burst = await Promise.all(Array.from({ length: 8 }, () => get("/")));
  assert.equal(burst.filter((res) => res.status === 200).length, 3);
  time = 1000;
  const blocked = await get("/");
  assert.equal(blocked.status, 429);
  assert.ok(Number(blocked.headers.get("Retry-After")) > 0);
  time = 120000;
  assert.equal((await get("/")).status, 200);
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
    "MySQL",
  ]) {
    assert.ok(html.includes(label));
    assert.ok(fullText.includes(label));
  }
});

test("repository discovery files match the canonical site's current documents", async (t) => {
  const get = await fixture(t, { origin: undefined });
  for (const name of ["llms.txt", "llms-full.txt"]) {
    const file = await readFile(new URL("../" + name, import.meta.url), "utf8");
    const response = await get("/" + name);
    assert.equal(response.status, 200);
    assert.equal(await response.text(), file);
  }
});

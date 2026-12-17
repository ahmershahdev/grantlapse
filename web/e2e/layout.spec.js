import assert from "node:assert/strict";
import { once } from "node:events";
import test from "node:test";
import { chromium } from "playwright-core";
import { createSite } from "../site.js";

test("read the public guide on desktop and mobile with the keyboard", async (t) => {
  const site = createSite({ origin: "https://docs.example.test" });
  site.listen(0, "127.0.0.1");
  await once(site, "listening");
  t.after(() => new Promise((done) => site.close(done)));
  const browser = await chromium.launch({
    executablePath: process.env.BROWSER_PATH,
  });
  t.after(() => browser.close());
  for (const width of [320, 390, 1360]) {
    const page = await browser.newPage({ viewport: { width, height: 850 } });
    await page.goto("http://127.0.0.1:" + site.address().port + "/");
    await page.keyboard.press("Tab");
    assert.equal(await page.locator(":focus").innerText(), "Skip to content");
    await Promise.all([
      page.waitForURL("**/#content"),
      page.keyboard.press("Enter"),
    ]);
    assert.equal(new URL(page.url()).hash, "#content");
    await page
      .getByRole("link", { name: "Explore the resource guide" })
      .click();
    await page.getByRole("navigation", { name: "Breadcrumb" }).waitFor();
    assert.equal(new URL(page.url()).pathname, "/guide");
    assert.ok(await page.locator("pre").isVisible());
    assert.equal(
      await page.evaluate(() => document.documentElement.scrollWidth),
      width,
    );
    assert.equal(
      await page.locator("h1").evaluate((h) => getComputedStyle(h).userSelect),
      "none",
    );
    assert.ok(
      await page
        .locator("h2")
        .evaluateAll((headings) =>
          headings.every(
            (heading) => getComputedStyle(heading).userSelect === "none",
          ),
        ),
    );
    assert.equal(
      await page.evaluate(
        () => getComputedStyle(document.documentElement).scrollbarWidth,
      ),
      "thin",
    );
    await page.close();
  }
});

test("offline navigation uses a safe fallback and recovers the original URL", async (t) => {
  const site = createSite({ origin: "https://docs.example.test" });
  const handler = site.listeners("request")[0];
  let healthy = true;
  site.removeListener("request", handler);
  site.on("request", (request, response) => {
    if (!healthy && request.url === "/health") {
      response.writeHead(503, { "Cache-Control": "no-store" });
      response.end();
    } else handler(request, response);
  });
  site.listen(0, "127.0.0.1");
  await once(site, "listening");
  t.after(() => new Promise((done) => site.close(done)));
  const browser = await chromium.launch({
    executablePath: process.env.BROWSER_PATH,
  });
  t.after(() => browser.close());
  const context = await browser.newContext({
    viewport: { width: 390, height: 850 },
  });
  const page = await context.newPage();
  const origin = "http://127.0.0.1:" + site.address().port;
  await page.goto(origin + "/robots.txt");
  await page.evaluate(async () => {
    await caches.open("grantlapse-offline-old");
    await caches.open("unrelated-cache");
  });
  await page.goto(origin);
  await page.waitForFunction(() => navigator.serviceWorker.controller !== null);
  const cacheNames = await page.evaluate(() => caches.keys());
  assert.ok(!cacheNames.includes("grantlapse-offline-old"));
  assert.ok(cacheNames.includes("unrelated-cache"));
  const requests = await page.evaluate(async () =>
    (
      await Promise.all(
        (await caches.keys()).map(async (name) =>
          (await (await caches.open(name)).keys()).map(
            (request) => new URL(request.url).pathname,
          ),
        ),
      )
    ).flat(),
  );
  assert.ok(requests.includes("/offline"));
  assert.ok(
    requests.every(
      (path) => path === "/offline" || path.startsWith("/assets/"),
    ),
  );
  healthy = false;
  await page.evaluate(() => window.dispatchEvent(new Event("online")));
  await page.locator("#network-status:not([hidden])").waitFor();
  assert.equal(await page.evaluate(() => navigator.onLine), true);
  healthy = true;
  await page.evaluate(() => window.dispatchEvent(new Event("online")));
  await page.locator("#network-status[hidden]").waitFor({ state: "attached" });
  await context.setOffline(true);
  await page.locator("#network-status:not([hidden])").waitFor();
  const result = await page.goto(origin + "/guide");
  assert.equal(result.status(), 503);
  await page.locator("[data-offline='true'] h1").waitFor();
  assert.match(await page.locator("h1").innerText(), /Connection unavailable/);
  const nonce = await page
    .locator("script[nonce]")
    .evaluate((script) => script.nonce);
  assert.ok(
    result
      .headers()
      ["content-security-policy"].includes("'nonce-" + nonce + "'"),
  );
  const retry = await page.reload();
  assert.equal(retry.status(), 503);
  const fresh = await page
    .locator("script[nonce]")
    .evaluate((script) => script.nonce);
  assert.notEqual(nonce, fresh);
  assert.ok(
    retry
      .headers()
      ["content-security-policy"].includes("'nonce-" + fresh + "'"),
  );
  await context.setOffline(false);
  await page.getByRole("heading", { name: "Resource guide." }).waitFor();
  assert.equal(new URL(page.url()).pathname, "/guide");
  await context.close();
});

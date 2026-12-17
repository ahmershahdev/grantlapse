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

import assert from "node:assert/strict";
import { generateKeyPairSync, sign } from "node:crypto";
import { once } from "node:events";
import test from "node:test";
import { chromium } from "playwright-core";
import axe from "axe-core";
import { createSite } from "../site.js";

test("dashboard signs in, submits and reviews requests without storing tokens", async (t) => {
  const issuer = "https://identity.example.test";
  const site = createSite({
    dashboard: {
      authority: issuer,
      clientId: "grantlapse-test",
      operatorOrigin: "https://operator.example.test",
    },
  });
  site.listen(0, "127.0.0.1");
  await once(site, "listening");
  t.after(() => new Promise((done) => site.close(done)));
  const browser = await chromium.launch({
    executablePath: process.env.BROWSER_PATH,
  });
  t.after(() => browser.close());
  const origin = "http://127.0.0.1:" + site.address().port;
  const page = await browser.newPage({ viewport: { width: 390, height: 850 } });
  const errors = [];
  page.on("pageerror", (error) => errors.push(error.message));
  const { privateKey, publicKey } = generateKeyPairSync("rsa", {
    modulusLength: 2048,
  });
  const key = {
    ...publicKey.export({ format: "jwk" }),
    kid: "fixture",
    alg: "RS256",
    use: "sig",
  };
  const encoded = (value) =>
    Buffer.from(JSON.stringify(value)).toString("base64url");
  let nonce, token;
  await page.route(issuer + "/**", async (route) => {
    const url = new URL(route.request().url());
    const claims = {
      issuer,
      authorization_endpoint: issuer + "/authorize",
      token_endpoint: issuer + "/token",
      jwks_uri: issuer + "/keys",
      response_types_supported: ["code"],
      subject_types_supported: ["public"],
      id_token_signing_alg_values_supported: ["RS256"],
      code_challenge_methods_supported: ["S256"],
    };
    if (url.pathname === "/.well-known/openid-configuration")
      return route.fulfill({ json: claims });
    if (url.pathname === "/keys")
      return route.fulfill({ json: { keys: [key] } });
    if (url.pathname === "/authorize") {
      assert.equal(url.searchParams.get("code_challenge_method"), "S256");
      assert.equal(url.searchParams.get("response_type"), "code");
      nonce = url.searchParams.get("nonce");
      const callback = new URL(url.searchParams.get("redirect_uri"));
      callback.searchParams.set("state", url.searchParams.get("state"));
      callback.searchParams.set("code", "fixture-code");
      return route.fulfill({
        status: 302,
        headers: { location: callback.href },
      });
    }
    if (url.pathname === "/token") {
      assert.ok(
        new URLSearchParams(route.request().postData()).get("code_verifier"),
      );
      const now = Math.floor(Date.now() / 1000);
      const payload = encoded({
        iss: issuer,
        sub: "alice",
        aud: "grantlapse-test",
        exp: now + 300,
        iat: now,
        nonce,
      });
      const unsigned =
        encoded({ alg: "RS256", kid: "fixture" }) + "." + payload;
      token =
        unsigned +
        "." +
        sign("RSA-SHA256", Buffer.from(unsigned), privateKey).toString(
          "base64url",
        );
      return route.fulfill({
        json: {
          id_token: token,
          access_token: "fixture-access",
          token_type: "Bearer",
          expires_in: 300,
        },
      });
    }
    return route.abort();
  });
  const requests = [
    {
      name: "active",
      uid: "active",
      resourceVersion: "1",
      requester: "alice",
      policy: "reports",
      reason: "Read report",
      durationMinutes: 5,
      emergency: false,
      phase: "Active",
      expiresAt: new Date(Date.now() + 300000).toISOString(),
      credentialSecret: "grantlapse-active",
      actions: ["revoke"],
    },
    {
      name: "review",
      uid: "review",
      resourceVersion: "1",
      requester: "bob",
      policy: "reports",
      reason: "Review report",
      durationMinutes: 5,
      emergency: false,
      phase: "Requested",
      expiresAt: null,
      credentialSecret: null,
      actions: ["approve", "deny"],
    },
  ];
  await page.route("**/v1/**", async (route) => {
    const request = route.request();
    assert.equal(request.headers().authorization, "Bearer " + token);
    const path = new URL(request.url());
    if (path.pathname.endsWith("/credential")) {
      assert.equal(path.searchParams.get("uid"), "active");
      return route.fulfill({
        json: {
          username: "gl_fixture",
          password: "fixture-password",
          engine: "PostgreSQL",
          host: "db",
          port: 5432,
          database: "reports",
          expiresAt: requests[0].expiresAt,
        },
      });
    }
    if (path.pathname === "/v1/audit") {
      if (path.searchParams.get("format") === "csv")
        return route.fulfill({
          status: 200,
          contentType: "text/csv",
          body: "event\nRequested\n",
        });
      return route.fulfill({
        json: {
          events: [
            {
              id: "audit",
              request: "active",
              policy: "reports",
              event: "Requested",
              phase: "Requested",
              actor: "alice",
              occurredAt: "2026-12-17T12:00:00Z",
            },
          ],
          truncated: false,
        },
      });
    }
    if (request.method() === "GET")
      return route.fulfill({
        json: {
          username: "alice",
          auditAvailable: true,
          policies: [
            {
              name: "reports",
              server: "db",
              role: "reader",
              maxDurationMinutes: 20,
            },
          ],
          requests,
        },
      });
    if (request.url().endsWith("/dashboard/requests")) {
      const input = request.postDataJSON();
      assert.equal(input.reason, "Check report");
      requests.push({
        name: "new",
        uid: "new",
        resourceVersion: "1",
        requester: "alice",
        policy: input.policy,
        reason: input.reason,
        durationMinutes: input.durationMinutes,
        emergency: input.emergency,
        phase: "Requested",
        expiresAt: null,
        credentialSecret: null,
        actions: ["confirm", "revoke"],
      });
      return route.fulfill({ status: 201, json: { name: "new", uid: "new" } });
    }
    assert.equal(request.postDataJSON().action, "approve");
    requests[1].phase = "Approved";
    requests[1].actions = [];
    return route.fulfill({ status: 204 });
  });
  const redirect = await fetch(origin + "/dashboard", { redirect: "manual" });
  assert.equal(redirect.status, 308);
  assert.equal(redirect.headers.get("Location"), "/dashboard/");
  await page.goto(origin);
  await page.getByRole("link", { name: "Dashboard" }).click();
  const signIn = page.getByRole("button", { name: "Sign in securely" });
  await signIn.waitFor();
  await page.keyboard.press("Tab");
  await page.keyboard.press("Tab");
  assert.equal(
    await signIn.evaluate((element) => element === document.activeElement),
    true,
  );
  await page.keyboard.press("Enter");
  await page.getByRole("heading", { name: "Manage your access." }).waitFor();
  await page.getByRole("button", { name: "Reveal credentials" }).click();
  await page.getByText("fixture-password", { exact: true }).waitFor();
  await page.getByRole("button", { name: "Hide credentials" }).click();
  await page
    .getByText("fixture-password", { exact: true })
    .waitFor({ state: "hidden" });
  await page.getByRole("heading", { name: "Audit history" }).waitFor();
  const [download] = await Promise.all([
    page.waitForEvent("download"),
    page.getByRole("button", { name: "Export CSV" }).click(),
  ]);
  assert.equal(download.suggestedFilename(), "grantlapse-audit.csv");
  await page.evaluate(axe.source);
  const result = await page.evaluate(() =>
    window.axe.run({ runOnly: ["wcag2a", "wcag2aa", "wcag21a", "wcag21aa"] }),
  );
  assert.deepEqual(
    result.violations.map((violation) => violation.id),
    [],
  );
  await page.getByLabel("Access policy").selectOption("reports");
  await page.getByLabel("Reason").fill("Check report");
  await page
    .getByRole("button", { name: "Request access", exact: true })
    .click();
  await page.getByText("Check report").waitFor();
  await page.getByRole("button", { name: "approve", exact: true }).click();
  await page
    .locator(".request")
    .filter({ hasText: "Review report" })
    .getByText("Approved", { exact: true })
    .waitFor();
  assert.equal(
    await page.evaluate(() => document.documentElement.scrollWidth),
    390,
  );
  assert.equal(
    await page.evaluate(
      () =>
        JSON.stringify(localStorage).includes("fixture-access") ||
        JSON.stringify(sessionStorage).includes("fixture-access"),
    ),
    false,
  );
  await page.getByRole("button", { name: "Sign out" }).click();
  await page.getByRole("button", { name: "Sign in securely" }).waitFor();
  assert.deepEqual(errors, []);
});

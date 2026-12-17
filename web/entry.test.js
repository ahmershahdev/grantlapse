import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import { syncBuiltinESMExports } from "node:module";
import { fork, execFile } from "node:child_process";
import { once } from "node:events";
import { promisify } from "node:util";
import { fileURLToPath } from "node:url";
import { dashboardHandler } from "./dashboard-server.js";

test("a missing dashboard bundle is unavailable and other filesystem failures propagate", (t) => {
  let code = "ENOENT";
  t.mock.method(fs, "readdirSync", () => {
    throw Object.assign(new Error("Fixture filesystem failure"), { code });
  });
  syncBuiltinESMExports();
  try {
    const options = {
      origin: "https://docs.example.test",
      authority: "https://id.example.test",
      clientId: "fixture",
      operatorOrigin: "https://operator.example.test",
    };
    const handler = dashboardHandler(options);
    assert.equal(handler.available, false);
    assert.equal(handler({ method: "GET" }, {}, "/dashboard/"), false);
    code = "ENOTDIR";
    assert.throws(() => dashboardHandler(options), { code: "ENOTDIR" });
  } finally {
    t.mock.restoreAll();
    syncBuiltinESMExports();
  }
});

test("the executable entry point honors default and configured listener options", async (t) => {
  const source = new URL("./site.js", import.meta.url);
  const preload = `
    import { Server } from "node:http";
    const listen = Server.prototype.listen;
    Server.prototype.listen = function(port, host) {
      this.once("listening", () => process.send({bound: this.address().port, port, host}));
      process.once("message", () => this.close(() => process.disconnect()));
      return listen.call(this, 0, "127.0.0.1");
    };
  `;
  const env = { ...process.env };
  for (const name of [
    "PORT",
    "HOST",
    "PUBLIC_ORIGIN",
    "PUBLIC_RATE_LIMIT_PEER",
    "PUBLIC_RATE_LIMIT_TOTAL",
    "OIDC_AUTHORITY",
    "OIDC_CLIENT_ID",
    "OPERATOR_ORIGIN",
  ])
    delete env[name];
  for (const configured of [false, true]) {
    const child = fork(fileURLToPath(source), [], {
      env: configured
        ? {
            ...env,
            PORT: "43210",
            HOST: "127.0.0.1",
            PUBLIC_RATE_LIMIT_PEER: "1",
            PUBLIC_RATE_LIMIT_TOTAL: "2",
          }
        : env,
      execArgv: [
        "--import",
        "data:text/javascript," + encodeURIComponent(preload),
      ],
      silent: true,
    });
    t.after(() => {
      if (child.exitCode === null) child.kill();
    });
    const [listener] = await once(child, "message", {
      signal: AbortSignal.timeout(20000),
    });
    assert.equal(listener.port, configured ? 43210 : 4173);
    assert.equal(listener.host, "127.0.0.1");
    const endpoint = "http://127.0.0.1:" + listener.bound + "/health";
    assert.equal((await fetch(endpoint)).status, 204);
    assert.equal((await fetch(endpoint)).status, configured ? 429 : 204);
    const exited = once(child, "exit");
    child.send("close");
    const [status] = await exited;
    assert.equal(status, 0);
  }
  const result = await promisify(execFile)(
    process.execPath,
    [
      "--input-type=module",
      "-e",
      "await import(" + JSON.stringify(source.href) + ")",
    ],
    { env, timeout: 20000 },
  );
  assert.equal(result.stdout, "");
});

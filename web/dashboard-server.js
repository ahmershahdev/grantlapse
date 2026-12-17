import { createHash, randomBytes } from "node:crypto";
import { readFileSync, readdirSync } from "node:fs";

const directory = new URL("./dist/dashboard/browser/", import.meta.url);
const routes = [
  ["GET", /^\/v1\/dashboard$/],
  ["GET", /^\/v1\/audit$/],
  ["GET", /^\/v1\/requests\/[a-z0-9][a-z0-9.-]{0,252}\/credential$/],
  ["POST", /^\/v1\/dashboard\/requests$/],
  ["POST", /^\/v1\/requests\/[a-z0-9][a-z0-9.-]{0,252}\/decision$/],
];

function secureUrl(value) {
  const url = new URL(value);
  if (
    url.protocol !== "https:" ||
    url.username ||
    url.password ||
    url.search ||
    url.hash
  ) {
    throw new TypeError("Dashboard endpoints must use HTTPS");
  }
  return url;
}

function loadBundle() {
  try {
    const files = new Map();
    for (const name of readdirSync(directory)) {
      const type = name.endsWith(".js")
        ? "text/javascript"
        : name.endsWith(".css")
          ? "text/css"
          : name === "logo.svg"
            ? "image/svg+xml"
            : null;
      if (!type || !/^[A-Za-z0-9._-]+$/.test(name)) continue;
      const bytes = readFileSync(new URL(name, directory));
      files.set("/dashboard/" + name, {
        bytes,
        type,
        tag: '"' + createHash("sha256").update(bytes).digest("hex") + '"',
      });
    }
    return {
      files,
      html: readFileSync(new URL("index.html", directory), "utf8"),
    };
  } catch (error) {
    if (error.code !== "ENOENT") throw error;
    return null;
  }
}

async function limitedBody(stream, limit) {
  const chunks = [];
  let length = 0;
  for await (const chunk of stream) {
    length += chunk.length;
    if (length > limit) throw new RangeError("Request body too large");
    chunks.push(Buffer.from(chunk));
  }
  return Buffer.concat(chunks);
}

export function dashboardHandler({
  origin,
  authority,
  clientId,
  operatorOrigin,
  fetcher = fetch,
}) {
  const bundle = loadBundle();
  const configured = Boolean(authority && clientId && operatorOrigin);
  const issuer = authority ? secureUrl(authority) : null;
  const upstream = operatorOrigin ? secureUrl(operatorOrigin) : null;
  async function proxy(req, res, path, send) {
    if (!configured) return send(503, "text/plain", "Dashboard unavailable");
    if (req.headers.origin && req.headers.origin !== origin)
      return send(403, "text/plain", "Forbidden origin");
    const site = req.headers["sec-fetch-site"];
    if (site && !["same-origin", "none"].includes(site))
      return send(403, "text/plain", "Forbidden origin");
    const token = req.headers.authorization;
    if (
      !token ||
      token.length > 16384 ||
      !/^Bearer [A-Za-z0-9._~+/=-]+$/i.test(token)
    )
      return send(401, "text/plain", "Sign in required");
    let body;
    if (req.method === "POST") {
      if (req.headers["content-type"]?.split(";")[0] !== "application/json")
        return send(415, "text/plain", "Expected JSON");
      if (Number(req.headers["content-length"]) > 8192)
        return send(413, "text/plain", "Request too large");
      body = await limitedBody(req, 8192);
    }
    const target = new URL(path, upstream);
    if (path === "/v1/audit" || path.endsWith("/credential"))
      target.search = new URL(req.url, origin).search;
    const response = await fetcher(target, {
      method: req.method,
      redirect: "error",
      signal: AbortSignal.timeout(10000),
      headers: {
        Authorization: token,
        ...(body ? { "Content-Type": "application/json" } : {}),
      },
      body,
    });
    if (!response.ok) {
      const retry = response.headers.get("Retry-After");
      if (retry && /^\d{1,6}$/.test(retry)) res.setHeader("Retry-After", retry);
      await response.body?.cancel();
      return send(response.status, "text/plain", "Request rejected");
    }
    const csv =
      path === "/v1/audit" &&
      response.headers.get("Content-Type")?.startsWith("text/csv");
    if (csv)
      res.setHeader(
        "Content-Disposition",
        "attachment; filename=grantlapse-audit.csv",
      );
    const bytes = response.body
      ? await limitedBody(response.body, (csv ? 8 : 2) * 1024 * 1024)
      : undefined;
    return send(
      response.status,
      csv ? "text/csv; charset=utf-8" : "application/json; charset=utf-8",
      bytes,
    );
  }
  const handle = (req, res, path, send, cached) => {
    if (
      routes.some(
        ([method, route]) => req.method === method && route.test(path),
      )
    ) {
      res.setHeader("X-Robots-Tag", "noindex, nofollow");
      void proxy(req, res, path, send).catch((error) => {
        if (!res.headersSent && !res.destroyed)
          send(
            error instanceof RangeError ? 413 : 502,
            "text/plain",
            "Request unavailable",
          );
      });
      return true;
    }
    if (!bundle || !["GET", "HEAD"].includes(req.method)) return false;
    if (path === "/dashboard") {
      res.writeHead(308, { Location: "/dashboard/" });
      res.end();
      return true;
    }
    if (path === "/dashboard/config") {
      res.setHeader("X-Robots-Tag", "noindex");
      send(
        configured ? 200 : 503,
        "application/json; charset=utf-8",
        JSON.stringify(configured ? { authority, clientId } : {}),
      );
      return true;
    }
    if (path === "/dashboard/") {
      const nonce = randomBytes(18).toString("base64");
      res.setHeader("X-Robots-Tag", "noindex, nofollow");
      res.setHeader(
        "Content-Security-Policy",
        `default-src 'none'; script-src 'nonce-${nonce}' 'strict-dynamic'; style-src 'self' 'nonce-${nonce}'; img-src 'self'; connect-src 'self'${issuer ? " " + issuer.origin : ""}; base-uri 'self'; frame-ancestors 'none'; form-action 'none'`,
      );
      send(
        200,
        "text/html; charset=utf-8",
        bundle.html
          .replaceAll("<script ", `<script nonce="${nonce}" `)
          .replace(
            "<grant-workspace>",
            `<grant-workspace ngCspNonce="${nonce}">`,
          ),
      );
      return true;
    }
    const asset = bundle.files.get(path);
    if (!asset) return false;
    cached(
      asset,
      path.endsWith("/logo.svg")
        ? "public, no-cache"
        : "public, max-age=31536000, immutable",
    );
    return true;
  };
  handle.available = Boolean(bundle && configured);
  return handle;
}

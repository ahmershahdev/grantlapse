import { createHash, randomBytes } from "node:crypto";
import { readFileSync } from "node:fs";
import { createServer } from "node:http";
import { pathToFileURL } from "node:url";
import { page } from "./pages.js";
import { plainGuide, repository, summary } from "./guide.js";
import { publicOrigin } from "./site-config.js";
import { dashboardHandler } from "./dashboard-server.js";

function asset(file, type) {
  const bytes = readFileSync(new URL(file, import.meta.url));
  const tag = createHash("sha256").update(bytes).digest("hex");
  return {
    path: "/assets/" + tag + "/" + file,
    type,
    bytes,
    tag: '"' + tag + '"',
  };
}

const style = asset("site.css", "text/css; charset=utf-8");
const logo = asset("logo.svg", "image/svg+xml");
const network = asset("network.js", "text/javascript; charset=utf-8");
const assets = new Map(
  [style, logo, network].map((entry) => [entry.path, entry]),
);
const paths = { style: style.path, logo: logo.path, network: network.path };
const workerSource = readFileSync(
  new URL("worker.js", import.meta.url),
  "utf8",
);

function cacheEntry(type, bytes) {
  const tag = createHash("sha256").update(bytes).digest("hex");
  return { type, bytes, tag: '"' + tag + '"' };
}

function worker(origin) {
  const precache = ["/offline", ...assets.keys()];
  const version = createHash("sha256")
    .update(workerSource)
    .update(page("/offline", origin, "version", paths))
    .update(JSON.stringify(precache))
    .digest("hex");
  return cacheEntry(
    "text/javascript; charset=utf-8",
    `const offlineCache=${JSON.stringify("grantlapse-offline-" + version)};\nconst precache=${JSON.stringify(precache)};\n${workerSource}`,
  );
}

export function createSite({
  origin = "https://grantlapse.ahmershah.dev",
  limit = 180,
  totalLimit = 1200,
  now = () => performance.timeOrigin + performance.now(),
  dashboard = {},
  peerAddress = (request) => request.socket.remoteAddress,
  serverOptions,
} = {}) {
  if (
    !Number.isSafeInteger(limit) ||
    limit < 1 ||
    !Number.isSafeInteger(totalLimit) ||
    totalLimit < 1
  ) {
    throw new RangeError("Invalid public request limits");
  }
  origin = publicOrigin(origin);
  const dashboardRoute = dashboardHandler({ origin, ...dashboard });
  const serviceWorker = worker(origin);
  const counts = new Map();
  const minute = 60_000;
  let window = Math.floor(now() / minute);
  let total = 0;
  const machinePages = new Map(
    [
      [
        "/robots.txt",
        [
          "text/plain",
          `User-agent: *\nAllow: /\nDisallow: /dashboard/\nDisallow: /v1/\nSitemap: ${origin}/sitemap.xml\n`,
        ],
      ],
      [
        "/sitemap.xml",
        [
          "application/xml",
          `<?xml version="1.0" encoding="UTF-8"?>\n<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">${["/", "/guide"].map((path) => "<url><loc>" + origin + path + "</loc></url>").join("")}</urlset>\n`,
        ],
      ],
      [
        "/llms.txt",
        [
          "text/plain",
          `# GrantLapse\n\n> ${summary}\n\n## Documentation\n\n- [Resource guide](${origin}/guide)\n- [Full text](${origin}/llms-full.txt)\n- [Source](${repository})\n`,
        ],
      ],
      ["/llms-full.txt", ["text/plain", plainGuide(origin)]],
    ].map(([path, [type, body]]) => [
      path,
      cacheEntry(type + "; charset=utf-8", body),
    ]),
  );
  return createServer(
    serverOptions ?? {
      maxHeaderSize: 8192,
      requestTimeout: 15000,
      headersTimeout: 10000,
    },
    (req, res) => {
      res.setHeader("X-Content-Type-Options", "nosniff");
      res.setHeader("Referrer-Policy", "no-referrer");
      res.setHeader("Cross-Origin-Resource-Policy", "same-origin");
      res.setHeader(
        "Permissions-Policy",
        "camera=(), microphone=(), geolocation=()",
      );
      res.setHeader("Strict-Transport-Security", "max-age=31536000");
      res.setHeader("Cache-Control", "no-store");
      res.setHeader(
        "Content-Security-Policy",
        "default-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'",
      );
      function send(code, type, body) {
        res.writeHead(code, { "Content-Type": type });
        res.end(req.method === "HEAD" ? undefined : body);
      }
      function html(code, route) {
        const nonce = randomBytes(18).toString("base64");
        res.setHeader(
          "Content-Security-Policy",
          `default-src 'none'; style-src 'self'; img-src 'self'; script-src 'nonce-${nonce}'; connect-src 'self'; worker-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'`,
        );
        if (code !== 200 || route === "/offline")
          res.setHeader("X-Robots-Tag", "noindex, follow");
        return send(
          code,
          "text/html; charset=utf-8",
          page(route, origin, nonce, paths, dashboardRoute.available),
        );
      }
      function cached(entry, directive) {
        res.setHeader("Cache-Control", directive);
        res.setHeader("ETag", entry.tag);
        const matches = req.headers["if-none-match"]?.split(",").some((tag) => {
          const candidate = tag.trim().replace(/^W\//, "");
          return candidate === "*" || candidate === entry.tag;
        });
        if (matches) {
          res.writeHead(304);
          return res.end();
        }
        return send(200, entry.type, entry.bytes);
      }
      const timestamp = now();
      const current = Math.floor(timestamp / minute);
      if (current > window) {
        counts.clear();
        total = 0;
        window = current;
      }
      const ip = peerAddress(req);
      const count = counts.get(ip) ?? 0;
      if (
        total >= totalLimit ||
        count >= limit ||
        (count === 0 && counts.size >= 8192)
      ) {
        res.setHeader(
          "Retry-After",
          String(
            Math.max(1, Math.ceil(((window + 1) * minute - timestamp) / 1000)),
          ),
        );
        return send(429, "text/plain", "Too many requests");
      }
      counts.set(ip, count + 1);
      total++;
      const path = req.url.split("?", 1)[0];
      if (dashboardRoute(req, res, path, send, cached)) return;
      if (!["GET", "HEAD"].includes(req.method)) {
        res.setHeader("Allow", "GET, HEAD");
        return send(405, "text/plain", "Method not allowed");
      }
      if (path === "/health") {
        res.writeHead(204);
        return res.end();
      }
      if (path === "/service-worker.js") {
        res.setHeader(
          "Content-Security-Policy",
          "default-src 'none'; connect-src 'self'",
        );
        return cached(serviceWorker, "no-cache");
      }
      if (path === "/" || path === "/guide" || path === "/offline") {
        return html(200, path);
      }
      const file = assets.get(path);
      if (file) {
        return cached(file, "public, max-age=31536000, immutable");
      }
      const document = machinePages.get(path);
      if (document) {
        return cached(document, "public, no-cache");
      }
      return html(404, "/404");
    },
  );
}

if (
  process.argv[1] &&
  import.meta.url === pathToFileURL(process.argv[1]).href
) {
  createSite({
    origin: process.env.PUBLIC_ORIGIN,
    limit: Number(process.env.PUBLIC_RATE_LIMIT_PEER ?? 180),
    totalLimit: Number(process.env.PUBLIC_RATE_LIMIT_TOTAL ?? 1200),
    dashboard: {
      authority: process.env.OIDC_AUTHORITY,
      clientId: process.env.OIDC_CLIENT_ID,
      operatorOrigin: process.env.OPERATOR_ORIGIN,
    },
  }).listen(Number(process.env.PORT ?? 4173), process.env.HOST ?? "127.0.0.1");
}

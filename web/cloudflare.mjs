import { env } from "cloudflare:workers";
import { httpServerHandler } from "cloudflare:node";
import { createSite } from "./site.js";

const server = createSite({
  origin: env.PUBLIC_ORIGIN,
  now: Date.now,
  serverOptions: {},
  peerAddress: (request) => request.headers["cf-connecting-ip"] || "unknown",
  dashboard: {
    authority: env.OIDC_AUTHORITY,
    clientId: env.OIDC_CLIENT_ID,
    operatorOrigin: env.OPERATOR_ORIGIN,
  },
});
const handler = httpServerHandler(server);

export default {
  async fetch(request, bindings, context) {
    const key = request.headers.get("CF-Connecting-IP") || "unknown";
    const { success } = await bindings.PUBLIC_LIMITER.limit({ key });
    if (!success) {
      return new Response("Too many requests", {
        status: 429,
        headers: {
          "Content-Type": "text/plain; charset=utf-8",
          "Cache-Control": "no-store",
          "Retry-After": "60",
          "X-Content-Type-Options": "nosniff",
          "Strict-Transport-Security": "max-age=31536000",
          "Cross-Origin-Resource-Policy": "same-origin",
          "Permissions-Policy": "camera=(), microphone=(), geolocation=()",
          "Referrer-Policy": "no-referrer",
          "Content-Security-Policy":
            "default-src 'none'; frame-ancestors 'none'; base-uri 'none'",
        },
      });
    }
    return handler.fetch(request, bindings, context);
  },
};

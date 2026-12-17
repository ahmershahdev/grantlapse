self.addEventListener("install", (event) => {
  event.waitUntil(
    caches
      .open(offlineCache)
      .then((cache) =>
        cache.addAll(
          precache.map(
            (path) =>
              new Request(path, { credentials: "omit", cache: "reload" }),
          ),
        ),
      ),
  );
});

self.addEventListener("activate", (event) => {
  event.waitUntil(
    (async () => {
      for (const name of await caches.keys()) {
        if (name.startsWith("grantlapse-offline-") && name !== offlineCache) {
          await caches.delete(name);
        }
      }
      await self.clients.claim();
    })(),
  );
});

self.addEventListener("fetch", (event) => {
  const { request } = event;
  const url = new URL(request.url);
  if (request.method !== "GET" || url.origin !== self.location.origin) return;
  if (
    !url.search &&
    precache.includes(url.pathname) &&
    url.pathname.startsWith("/assets/")
  ) {
    event.respondWith(
      caches
        .open(offlineCache)
        .then(async (cache) => (await cache.match(request)) || fetch(request)),
    );
    return;
  }
  if (
    request.mode !== "navigate" ||
    ["/api/", "/v1/", "/admission/", "/assets/", "/dashboard/"].some((prefix) =>
      url.pathname.startsWith(prefix),
    )
  )
    return;
  event.respondWith(
    fetch(request).catch(async () => {
      const cached = await (await caches.open(offlineCache)).match("/offline");
      if (!cached) return Response.error();
      const headers = new Headers(cached.headers);
      const policy = headers.get("Content-Security-Policy");
      const original = policy?.match(/'nonce-([A-Za-z0-9+/=]+)'/)?.[1];
      if (!original) return Response.error();
      const nonce = btoa(
        String.fromCharCode(...crypto.getRandomValues(new Uint8Array(18))),
      );
      headers.set(
        "Content-Security-Policy",
        policy.replace("'nonce-" + original + "'", "'nonce-" + nonce + "'"),
      );
      headers.delete("Content-Length");
      headers.delete("Content-Encoding");
      const html = (await cached.text()).replaceAll(
        'nonce="' + original + '"',
        'nonce="' + nonce + '"',
      );
      return new Response(html, { status: 503, headers });
    }),
  );
});

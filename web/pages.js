import {
  emergency,
  example,
  lifecycle,
  maintainer,
  repository,
  resources,
  summary,
} from "./guide.js";

const home = `
<section class="hero">
  <div class="intro"><p class="eyebrow">Database access control</p>
  <h1>Access with<br>an <em>end time.</em></h1>
  <p class="lede">GrantLapse gives each approved PostgreSQL, MySQL or SQL Server request its own login. When time runs out, the operator closes its sessions and removes access.</p>
  <a class="cta" href="/guide">Explore the resource guide <span aria-hidden="true">↗</span></a></div>
  <figure class="instrument"><figcaption><span>Grant duration</span><span>Example</span></figcaption>
  <div class="dial"><div><b>01<span>:</span>00</b><small>HOURS : MINUTES</small></div></div>
  <div class="readout"><span>Policy role</span><code>reporting_reader</code></div></figure>
</section>
<section class="model" aria-labelledby="model-title"><h2 id="model-title">The resource model</h2>
<div class="cards">${resources.map(([kind, title, body]) => `<article><code>${kind}</code><h3>${title}</h3><p>${body}</p></article>`).join("")}</div></section>`;

const guide = `<div class="guide"><nav aria-label="Breadcrumb"><a href="/">Home</a> / <span aria-current="page">Resource guide</span></nav>
<h1>Resource <em>guide.</em></h1><p class="lede">Follow an access request from a named policy to its database.</p>
${resources.map(([kind, title, body]) => `<section><p class="eyebrow">${kind}</p><h2>${title}</h2><p>${body}</p></section>`).join("")}
<section><h2>From request to removal</h2><ol class="lifecycle">${lifecycle.map(([title, body]) => `<li><strong>${title}</strong><p>${body}</p></li>`).join("")}</ol><p>${emergency}</p></section>
<section><h2>Read a request</h2><p>This example describes one hour of reporting access. The policy supplies the role and approvers.</p>
<pre tabindex="0" aria-label="Example AccessRequest YAML"><code>${example}</code></pre></section>
<p><a href="${repository}/blob/main/docs/roadmap.md">View the project roadmap ↗</a></p></div>`;

const notFound = `<section class="state-page">
<div class="state-mark" aria-hidden="true">404<span></span></div>
<h1>Page <em>not found.</em></h1>
<p class="lede">This address does not lead to a page on GrantLapse. Return to the project overview or open the resource guide.</p>
<div class="state-actions"><a class="cta" href="/">Return home <span aria-hidden="true">↗</span></a><a href="/guide">Resource guide</a></div>
</section>`;

const offlinePage = `<section class="state-page">
<div class="state-mark" aria-hidden="true">OFFLINE<span></span></div>
<h1>Connection <em>unavailable.</em></h1>
<p class="lede">GrantLapse cannot reach its server right now. This page will reconnect automatically when the server becomes available.</p>
<div class="state-actions"><button class="cta" type="button" id="retry-connection">Retry connection <span aria-hidden="true">↗</span></button></div>
</section>`;

export function page(path, origin, nonce, assets, workspace = false) {
  const isGuide = path === "/guide";
  const isPublic = path === "/" || isGuide;
  const isOffline = path === "/offline";
  const title = !isPublic
    ? isOffline
      ? "Offline · GrantLapse"
      : "Page not found · GrantLapse"
    : isGuide
      ? "Resource guide · GrantLapse"
      : "GrantLapse · Temporary database access";
  const canonical = origin + path;
  const image = origin + assets.social;
  const imageAlt =
    "GrantLapse: access with an end time for PostgreSQL, MySQL and SQL Server";
  const schema = [
    {
      "@type": "WebSite",
      "@id": origin + "/#website",
      name: "GrantLapse",
      url: origin + "/",
    },
    {
      "@type": "SoftwareSourceCode",
      name: "GrantLapse",
      codeRepository: repository,
      description: summary,
      url: origin + "/",
      image,
      license: "https://www.apache.org/licenses/LICENSE-2.0",
      maintainer: {
        "@type": "Person",
        name: maintainer.name,
        url: maintainer.website,
        email: maintainer.email,
      },
    },
  ];
  if (isGuide)
    schema.push({
      "@type": "BreadcrumbList",
      itemListElement: [
        { "@type": "ListItem", position: 1, name: "Home", item: origin + "/" },
        {
          "@type": "ListItem",
          position: 2,
          name: "Resource guide",
          item: canonical,
        },
      ],
    });
  return `<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>${title}</title><meta name="theme-color" content="#153e36">
${isPublic ? `<meta name="description" content="${summary}"><link rel="canonical" href="${canonical}"><link rel="describedby" href="${origin}/llms.txt"><meta property="og:title" content="${title}"><meta property="og:description" content="${summary}"><meta property="og:type" content="website"><meta property="og:url" content="${canonical}"><meta property="og:site_name" content="GrantLapse"><meta property="og:image" content="${image}"><meta property="og:image:type" content="image/png"><meta property="og:image:width" content="1200"><meta property="og:image:height" content="630"><meta property="og:image:alt" content="${imageAlt}"><meta name="twitter:card" content="summary_large_image"><meta name="twitter:title" content="${title}"><meta name="twitter:description" content="${summary}"><meta name="twitter:image" content="${image}"><meta name="twitter:image:alt" content="${imageAlt}"><script type="application/ld+json" nonce="${nonce}">${JSON.stringify({ "@context": "https://schema.org", "@graph": schema })}</script>` : '<meta name="robots" content="noindex, follow">'}
<link rel="icon" type="image/svg+xml" href="${assets.logo}"><link rel="stylesheet" href="${assets.style}">
<script defer nonce="${nonce}" src="${assets.network}"></script>
</head><body${isOffline ? ' data-offline="true"' : ""}><a class="skip" href="#content">Skip to content</a><header><div class="wrap bar">
<a class="brand" href="/"><img src="${assets.logo}" alt="" width="34" height="34">GrantLapse</a>
<nav aria-label="Main"><a href="/guide"${isGuide ? ' aria-current="page"' : ""}>Guide</a>${isPublic && workspace ? '<a href="/dashboard/">Dashboard</a>' : ""}<a href="${repository}">GitHub ↗</a></nav></div></header>
<div class="network-status" id="network-status" role="status" hidden>Connection unavailable. Reconnecting automatically.</div>
<main class="wrap" id="content">${isPublic ? (isGuide ? guide : home) : isOffline ? offlinePage : notFound}</main>
<footer><div class="wrap bar"><span>GrantLapse · Apache 2.0</span><div class="maintainer"><span>Maintained by <a href="${maintainer.website}">${maintainer.name}</a></span><a href="mailto:${maintainer.email}">${maintainer.email}</a></div></div></footer></body></html>`;
}

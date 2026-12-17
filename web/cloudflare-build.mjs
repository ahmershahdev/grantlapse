import { copyFileSync, cpSync, mkdirSync, rmSync } from "node:fs";
import { fileURLToPath } from "node:url";

const root = new URL("./", import.meta.url);
const output = new URL("dist/cloudflare/", root);
rmSync(fileURLToPath(output), { recursive: true, force: true });
mkdirSync(output, { recursive: true });
for (const file of [
  "cloudflare.mjs",
  "site.js",
  "pages.js",
  "guide.js",
  "site-config.js",
  "dashboard-server.js",
  "site.css",
  "logo.svg",
  "social.png",
  "network.js",
  "worker.js",
]) {
  copyFileSync(new URL(file, root), new URL(file, output));
}
const destination = new URL("dist/dashboard/browser/", output);
mkdirSync(destination, { recursive: true });
cpSync(new URL("dist/dashboard/browser/", root), destination, {
  recursive: true,
});

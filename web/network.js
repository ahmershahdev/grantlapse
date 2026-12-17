const banner = document.querySelector("#network-status");
const offline = document.body.dataset.offline === "true";
let revision = 0;
let pending;

function show(connected) {
  banner.hidden = connected || offline;
}

async function checkConnection() {
  const version = ++revision;
  pending?.abort();
  if (!navigator.onLine) show(false);
  const controller = new AbortController();
  pending = controller;
  const timeout = setTimeout(() => controller.abort(), 5000);
  let connected = false;
  try {
    const response = await fetch("/health", {
      method: "HEAD",
      cache: "no-store",
      signal: controller.signal,
    });
    connected = response.status === 204;
  } catch {
    connected = false;
  } finally {
    clearTimeout(timeout);
  }
  if (version !== revision) return;
  show(connected);
  if (connected && offline) {
    if (location.pathname === "/offline") location.replace("/");
    else location.reload();
  }
}

window.addEventListener("online", checkConnection);
window.addEventListener("offline", checkConnection);
document.addEventListener("visibilitychange", () => {
  if (!document.hidden) void checkConnection();
});
document
  .querySelector("#retry-connection")
  ?.addEventListener("click", checkConnection);
setInterval(() => {
  if (!document.hidden) void checkConnection();
}, 15000);
void checkConnection();

if ("serviceWorker" in navigator) {
  navigator.serviceWorker
    .register("/service-worker.js", { updateViaCache: "none" })
    .catch(() => {});
}

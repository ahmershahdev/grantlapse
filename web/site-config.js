export const defaultOrigin = "https://grantlapse.ahmershah.dev";

export function publicOrigin(value) {
  const url = new URL(value);
  const host = url.hostname.replace(/\.$/, "");
  const label = /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/;
  if (
    !host.startsWith("[") &&
    (host.length > 253 || !host.split(".").every((part) => label.test(part)))
  ) {
    throw new TypeError("Public origin requires a valid hostname");
  }
  if (url.protocol !== "https:" || url.href !== url.origin + "/") {
    throw new TypeError(
      "Public origin must be an HTTPS origin without a path or credentials",
    );
  }
  return url.origin;
}

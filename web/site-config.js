export function publicOrigin(value) {
  const url = new URL(value);
  if (url.protocol !== "https:" || url.href !== url.origin + "/") {
    throw new TypeError(
      "Public origin must be an HTTPS origin without a path or credentials",
    );
  }
  return url.origin;
}

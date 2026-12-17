import assert from "node:assert/strict";
import test from "node:test";
import { publicOrigin } from "./site-config.js";

test("normalizes the optional trailing slash", () => {
  assert.equal(
    publicOrigin("https://docs.example.test/"),
    "https://docs.example.test",
  );
});

test("rejects insecure or ambiguous public origins", () => {
  for (const value of [
    undefined,
    "http://example.test",
    "https://u@example.test",
    "https://example.test/path",
    "https://example.test/?q=1",
    "https://example.test/#top",
    "https://data..example.test",
    "https://docs_internal.example.test",
    "https://a&b.example.test",
  ]) {
    assert.throws(() => publicOrigin(value));
  }
});

test("accepts international domain names and bracketed IPv6 origins", () => {
  assert.equal(
    publicOrigin("https://bücher.example"),
    "https://xn--bcher-kva.example",
  );
  assert.equal(publicOrigin("https://[::1]:8443"), "https://[::1]:8443");
});

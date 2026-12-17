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
  ]) {
    assert.throws(() => publicOrigin(value));
  }
});

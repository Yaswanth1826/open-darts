import assert from "node:assert/strict";
import { test } from "node:test";
import { MAX_BATCH, MAX_PAYLOAD, parseBatch, parseCursor, shouldReplace } from "./matches";

const ok = { id: 1_700_000_000_000, payload: "X01|a", updated: 5, deleted: false };

test("a good batch passes through", () => {
  assert.deepEqual(parseBatch([ok]), [ok]);
});

test("a deleted game keeps no payload", () => {
  assert.deepEqual(parseBatch([{ ...ok, payload: "old", deleted: true }]), [{ ...ok, payload: "", deleted: true }]);
});

test("empty, oversized or non-array batches are refused", () => {
  assert.throws(() => parseBatch([]));
  assert.throws(() => parseBatch("x"));
  assert.throws(() => parseBatch(new Array(MAX_BATCH + 1).fill(ok)));
});

test("bad fields are refused", () => {
  assert.throws(() => parseBatch([{ ...ok, id: 0 }]));
  assert.throws(() => parseBatch([{ ...ok, id: 1.5 }]));
  assert.throws(() => parseBatch([{ ...ok, updated: "5" }]));
  assert.throws(() => parseBatch([{ ...ok, deleted: 0 }]));
  assert.throws(() => parseBatch([{ ...ok, payload: "" }]));
  assert.throws(() => parseBatch([{ ...ok, payload: "x".repeat(MAX_PAYLOAD + 1) }]));
  assert.throws(() => parseBatch([null]));
});

test("only a newer change replaces the stored game", () => {
  assert.equal(shouldReplace(undefined, ok), true);
  assert.equal(shouldReplace({ updated: 4 }, ok), true);
  assert.equal(shouldReplace({ updated: 5 }, ok), false);
  assert.equal(shouldReplace({ updated: 9 }, ok), false);
  assert.equal(shouldReplace({}, ok), true);
});

test("a cursor is a positive whole number or zero", () => {
  assert.equal(parseCursor(123), 123);
  assert.equal(parseCursor(-1), 0);
  assert.equal(parseCursor("5"), 0);
  assert.equal(parseCursor(undefined), 0);
});

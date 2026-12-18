import test from "node:test";
import assert from "node:assert/strict";
import { DeliveryWindow, stopReason } from "./delivery.mjs";

test("late recipients and duplicates do not hide an older gap", () => {
  const samples = new DeliveryWindow(2);
  const first = samples.start("a", 0);
  const second = samples.start("b", 1);
  first.received.set(1, 1).set(1, 2);
  second.received.set(1, 2).set(2, 3);
  assert.equal(samples.oldestPending(), first);
  first.received.set(2, 4);
  assert.equal(samples.oldestPending(), undefined);
  assert.equal(samples.get("a"), first);
  assert.deepEqual([...samples.values()], [first, second]);
});

test("switching nodes drops incomplete warmup state", () => {
  const samples = new DeliveryWindow(1);
  samples.start("a", 0).received.set(0, 0);
  assert.equal(samples.oldestPending(), undefined);
  samples.start("b", 1);
  samples.clear();
  const next = samples.start("c", 2);
  assert.equal(samples.oldestPending(), next);
  assert.equal(samples.get("b"), undefined);
});

test("the same guards identify the triggering limit", () => {
  assert.equal(stopReason(0,0,31,500,3000), null);
  assert.equal(stopReason(1,0,0,0,0), "request_failed");
  assert.equal(stopReason(0,1,0,0,0), "socket_closed");
  assert.equal(stopReason(0,0,32,0,0), "pending_limit");
  assert.equal(stopReason(0,0,0,501,0), "driver_lag");
  assert.equal(stopReason(0,0,0,0,3001), "delivery_timeout");
});

import assert from "node:assert/strict";
import fs from "node:fs";
import { syncBuiltinESMExports } from "node:module";
import test from "node:test";

function mockDriver(t, onLog = () => {}) {
  const sockets = [];
  const original = { argv: process.argv, code: process.exitCode, socket: globalThis.WebSocket };
  const read = fs.readFileSync;
  const log = t.mock.method(console, "log", (value) => onLog(value, sockets));
  t.after(() => {
    process.argv = original.argv;
    process.exitCode = original.code;
    globalThis.WebSocket = original.socket;
    t.mock.restoreAll();
    syncBuiltinESMExports();
  });
  t.mock.method(fs, "readFileSync", (path, ...args) => path === "/fixture/rooms.json"
    ? JSON.stringify([{team: 1, tokens: Array(10).fill("test")}])
    : read(path, ...args));
  syncBuiltinESMExports();
  process.argv = ["node", "load.mjs", "10", "10", "1"];
  globalThis.WebSocket = class {
    constructor(url) {
      this.url = url;
      sockets.push(this);
      queueMicrotask(() => this.onopen());
    }
    send(frame) {
      if (frame.startsWith("CONNECT")) queueMicrotask(() => this.onmessage({data:"CONNECTED"}));
    }
    close() {
      if (!this.closed) {
        this.closed = true;
        this.onclose();
      }
    }
  };
  return { sockets, log };
}

test("an ERROR after CONNECTED fails the run even if every message arrived", async (t) => {
  const { sockets, log } = mockDriver(t);
  t.mock.method(globalThis, "fetch", async (_, options) => {
    if (!options.body) return Response.json({result: {contents: []}});
    const {message} = JSON.parse(options.body);
    for (const ws of sockets) ws.onmessage({data: "MESSAGE\n\n" + options.body});
    if (message.endsWith("-1")) sockets[0].onmessage({data: "ERROR\n\nprivate-detail"});
    return Response.json({result: {message, id: 1}});
  });
  await import("./load.mjs");
  assert.equal(process.exitCode, 2);
  const output = log.mock.calls.at(-1).arguments[0];
  assert.ok(!output.includes("private-detail"));
  const result = JSON.parse(output);
  assert.equal(result.stop.reason, "stomp_error");
  assert.equal(result.stompErrors, 1);
  assert.equal(result.missing, 0);
});

for (const scenario of ["normal", "extra-close", "wrong-node", "missing-history"]) {
  test("node switch: " + scenario, async (t) => {
    const { sockets, log } = mockDriver(t, (value, clients) => {
      if (value !== "READY_FOR_BLUE_STOP") return;
      const targets = clients.filter(ws => ws.url.includes("blue:"));
      if (scenario === "wrong-node") targets[0] = clients[1];
      for (const ws of targets) ws.close();
    });
    process.argv = ["node", "load.mjs", "10", "1", "10", "2", "switch"];
    let missed;
    t.mock.method(globalThis, "fetch", async (_, options) => {
      if (!options.body) {
        const contents = missed && scenario !== "missing-history" ? [missed] : [];
        return Response.json({result: {contents}});
      }
      const msg = JSON.parse(options.body);
      if (msg.message.endsWith("-1")) missed = msg;
      for (const ws of sockets) {
        if (!ws.closed) ws.onmessage({data: "MESSAGE\n\n" + options.body});
      }
      if (scenario === "extra-close" && msg.message.endsWith("-2")) sockets[1].close();
      return Response.json({result: {...msg, id: 1}});
    });
    const run = import("./load.mjs?switch=" + scenario);
    if (scenario === "normal") {
      await run;
      const result = JSON.parse(log.mock.calls.at(-1).arguments[0]);
      assert.equal(result.recovered, 5);
      assert.equal(result.delivered, 10);
    } else {
      const reason = {
        "extra-close": /Unexpected disconnection/,
        "wrong-node": /Blue disconnections/,
        "missing-history": /Recovery failed/,
      }[scenario];
      await assert.rejects(run, reason);
    }
  });
}

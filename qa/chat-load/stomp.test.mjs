import assert from "node:assert/strict";
import fs from "node:fs";
import { syncBuiltinESMExports } from "node:module";
import test from "node:test";

test("an ERROR after CONNECTED fails the run even if every message arrived", async (t) => {
  const sockets = [];
  const original = { argv: process.argv, code: process.exitCode, socket: globalThis.WebSocket };
  const read = fs.readFileSync;
  const log = t.mock.method(console, "log", () => {});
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
    constructor() {
      sockets.push(this);
      queueMicrotask(() => this.onopen());
    }
    send(frame) {
      if (frame.startsWith("CONNECT")) queueMicrotask(() => this.onmessage({data:"CONNECTED"}));
    }
    close() {}
  };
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

import { readFileSync } from "node:fs";
import { setTimeout as sleep } from "node:timers/promises";
import { randomUUID } from "node:crypto";
import { DeliveryWindow, stopReason } from "./delivery.mjs";

const [users = 10, rate = 1, seconds = 10, nodes = 2] = process.argv.slice(2).map(Number);
if (![10, 50, 100, 300].includes(users) || ![1, 10, 50, 100].includes(rate) ||
    !Number.isInteger(seconds) || seconds < 1 || seconds > 120 || ![1, 2].includes(nodes)) {
  throw Error("Expected users (10/50/100/300), rate (1/10/50/100), seconds (1..120), nodes (1/2)");
}
const { team, tokens } = JSON.parse(readFileSync("/fixture/rooms.json")).find(r => r.tokens.length === users);
let greenOnly = false;
const host = i => greenOnly || i % nodes ? "green:8080" : "blue:8080";
const run = randomUUID();
const clients = [];
const closedClients = new Set();
const samples = new DeliveryWindow(users);
let duplicates = 0, closes = 0, failed = 0, stompErrors = 0;
const now = () => performance.now();
const pct = (values, p) => Math.round(values.toSorted((a,b) => a-b)[Math.ceil(values.length*p)-1] ?? -1);
const api = async (i, message) => {
  const response = await fetch("http://" + host(i) + "/api/chat/" + team + (message ? "" : "?size=50"), {
    signal: AbortSignal.timeout(12000),
    headers: {Authorization: "Bearer " + tokens[i], "Content-Type": "application/json"},
    ...(message ? {method: "POST", body: JSON.stringify({message})} : {}),
  });
  if (!response.ok) throw Error("Chat HTTP " + response.status);
  const result = (await response.json()).result;
  if (message && (!result.id || result.message !== message)) throw Error("Bad acknowledgement");
  return result;
};

function connect(i) {
  return new Promise((resolve,reject) => {
    const ws = new WebSocket("ws://" + host(i) + "/ws/websocket");
    clients.push(ws);
    const timeout = setTimeout(() => reject(Error("Connect timeout")), 15000);
    ws.onerror = () => reject(Error("WebSocket error"));
    ws.onclose = () => { closes++; closedClients.add(ws); };
    ws.onopen = () => ws.send("CONNECT\naccept-version:1.2\nhost:localhost\nheart-beat:0,0\nAuthorization:Bearer " + tokens[i] + "\n\n\0");
    ws.onmessage = event => {
      const frame = event.data;
      if (frame.startsWith("CONNECTED")) {
        ws.send("SUBSCRIBE\nid:room\ndestination:/sub/api/chat/" + team + "\n\n\0");
        clearTimeout(timeout);
        resolve();
      } else if (frame.startsWith("MESSAGE")) {
        const msg = JSON.parse(frame.slice(frame.indexOf("\n\n")+2).replace(/\0$/, ""));
        const sample = samples.get(msg.message);
        if (!sample) return;
        if (sample.received.has(i)) duplicates++;
        else sample.received.set(i, now()-sample.start);
      } else if (frame.startsWith("ERROR")) {
        // After CONNECTED the promise is settled. Count errors independently of it.
        stompErrors++;
        clearTimeout(timeout);
        reject(Error("STOMP error"));
      }
    };
  });
}

async function publish(n) {
  const message = run + "-" + n;
  const sample = samples.start(message, now());
  try {
    await api(n % users, message);
    sample.ack = now()-sample.start;
  } catch { failed++; }
}

async function settle(ms) {
  const until = now()+ms;
  while (!stompErrors && now()<until && samples.oldestPending()) await sleep(50);
}

async function main() {
  for (let i=0; i<users; i+=10) {
    await Promise.all(tokens.slice(i,i+10).map((_,k) => connect(i+k)));
  }
  await sleep(500);
  await publish(0);
  await settle(10000);
  const warm = samples.get(run+"-0");
  if (stompErrors || failed || warm.received.size !== users) throw Error("Warmup failed: delivered "+warm.received.size+"/"+users+", STOMP errors "+stompErrors);
  await Promise.all(Array.from({length:nodes},(_,i) => api(i)));
  if (process.argv[6] === "switch") {
    if (nodes !== 2 || users !== 10) throw Error("Switch requires ten users on two nodes");
    const blueUsers = [0, 2, 4, 6, 8];
    if (closes) throw Error("Unexpected disconnection before node switch");
    console.log("READY_FOR_BLUE_STOP");
    const deadline = now()+90000;
    while (!stompErrors && closes < 5 && now() < deadline) await sleep(100);
    if (stompErrors) throw Error("STOMP error during node switch");
    if (closes !== blueUsers.length || !blueUsers.every(i => closedClients.has(clients[i]))) {
      throw Error("Expected exactly five Blue disconnections");
    }
    greenOnly = true;
    await publish(1);
    await sleep(500);
    const missed = samples.get(run+"-1");
    if (missed.received.size !== 5) throw Error("Green delivery mismatch");
    const reconnect = now();
    await Promise.all(blueUsers.map(async i => {
      await connect(i);
      const page = await api(i);
      if (page.contents.filter(m => m.message === run+"-1").length !== 1) throw Error("Recovery failed");
    }));
    const recoveryMs = Math.round(now()-reconnect);
    samples.clear();
    await sleep(500);
    await publish(2);
    await settle(5000);
    if (closes !== blueUsers.length) throw Error("Unexpected disconnection during recovery");
    if (samples.get(run+"-2").received.size !== users || stompErrors || failed || duplicates) throw Error("Delivery after switch failed");
    console.log(JSON.stringify({recovered:5,recoveryMs,delivered:users}));
    return;
  }
  samples.clear();
  const pending = [], history = [], start = now();
  let maxLag = 0, outstanding = 0, peakOutstanding = 0, stop = null;
  for (let i=1; i<=rate*seconds; i++) {
    const due = start + (i-1)*1000/rate;
    await sleep(Math.max(0,due-now()));
    maxLag = Math.max(maxLag,now()-due);
    const oldest = samples.oldestPending();
    const age = oldest ? now()-oldest.start : 0;
    const reason = stompErrors ? "stomp_error" : stopReason(failed, closes, outstanding, maxLag, age);
    if (reason) {
      stop = {reason, elapsedMs:Math.round(now()-start), outstanding, oldestMs:Math.round(age)};
      break;
    }
    outstanding++;
    peakOutstanding = Math.max(peakOutstanding, outstanding);
    pending.push(publish(i).finally(() => outstanding--));
    if (i % rate === 0) {
      const t = now();
      pending.push(api((i/rate)%users).then(() => history.push(now()-t)).catch(() => failed++));
    }
  }
  await Promise.all(pending);
  await settle(8000);
  const rows = [...samples.values()];
  const delivery = rows.flatMap(s => [...s.received.values()]);
  const ack = rows.map(s => s.ack).filter(Number.isFinite);
  const missing = users*rows.length-delivery.length;
  const phase95 = (items) => ({
    ack: pct(items.map(s => s.ack).filter(Number.isFinite), .95),
    delivery: pct(items.flatMap(s => [...s.received.values()]), .95)
  });
  const result = {first2s:phase95(rows.slice(0,2*rate)),later:phase95(rows.slice(2*rate)),users,rate,seconds,nodes,sent:rows.length,delivered:delivery.length,missing,duplicates,failed,closes,
    ack95:pct(ack,.95),delivery50:pct(delivery,.5),delivery95:pct(delivery,.95),delivery99:pct(delivery,.99),
    historyCount:history.length,history95:pct(history,.95),driverLag:Math.round(maxLag),peakOutstanding,stompErrors,stop};
  console.log(JSON.stringify(result));
  if (missing || duplicates || failed || closes || stompErrors || rows.length !== rate*seconds) process.exitCode=2;
  else if (result.delivery95>300 || result.history95>300 || result.ack95>300) process.exitCode=3;
}

try { await main(); } finally { clients.forEach(ws=>ws.close()); }

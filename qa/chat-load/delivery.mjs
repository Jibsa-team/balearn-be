// Publish order is monotonic. Completed samples stay available for late duplicates.
export class DeliveryWindow {
  #byMessage = new Map();
  #rows = [];
  #firstPending = 0;
  #users;

  constructor(users) { this.#users = users; }

  start(message, start) {
    const row = {start, received: new Map()};
    this.#byMessage.set(message, row);
    this.#rows.push(row);
    return row;
  }

  get(message) { return this.#byMessage.get(message); }
  values() { return this.#byMessage.values(); }

  oldestPending() {
    while (this.#rows[this.#firstPending]?.received.size === this.#users) {
      this.#firstPending++;
    }
    return this.#rows[this.#firstPending];
  }

  clear() {
    this.#byMessage.clear();
    this.#rows.length = 0;
    this.#firstPending = 0;
  }
}

export function stopReason(failed, closes, outstanding, lag, age) {
  if (failed) return "request_failed";
  if (closes) return "socket_closed";
  if (outstanding >= 32) return "pending_limit";
  if (lag > 500) return "driver_lag";
  if (age > 3000) return "delivery_timeout";
  return null;
}

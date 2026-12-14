#!/bin/sh
set -eu

config=/tmp/balearn-edge-qa.Caddyfile
cat > "$config" <<'CADDY'
{
    admin off
    metrics
}
import /qa/agents/edge-metrics.caddy
http://:9190 {
    respond ok
}
CADDY

caddy run --config "$config" --adapter caddyfile > /tmp/balearn-edge-qa.log 2>&1 &
pid=$!
trap 'kill "$pid" 2>/dev/null || true' EXIT

ready=false
for attempt in 1 2 3 4 5; do
    if wget -T 2 -qO- http://127.0.0.1:9190/ > /dev/null 2>&1; then
        ready=true
        break
    fi
    sleep 1
done
if [ "$ready" = false ]; then
    cat /tmp/balearn-edge-qa.log >&2
    exit 1
fi

metrics=$(wget -T 2 -qO- http://127.0.0.1:9180/metrics)
printf '%s\n' "$metrics" | grep -q '^# HELP caddy_'
other_path=$(wget -T 2 -SO- http://127.0.0.1:9180/ 2>&1 || true)
printf '%s\n' "$other_path" | grep -q '404 Not Found'

"""Explicit maintenance transition. Never called by an unattended rollout."""

import json
import re
import time

CLOSED = """header Retry-After 60
header Cache-Control no-store
respond "Maintenance" 503
"""
OPEN = "# Normal admission\n"


def stopped(state, allowed):
    if (state["Status"] != "exited" or state["Running"] or state["OOMKilled"]
            or state["Error"] or state["ExitCode"] not in allowed):
        raise RuntimeError("Process did not exit cleanly")


def inactive(state):
    # Only for explicit recovery after a failed process, never proof of a
    # graceful forward drain. The operator must reconcile incomplete writes.
    if (state["Status"] not in ("exited", "created") or state["Pid"] != 0
            or state["Running"] or state["Restarting"] or state["Paused"]):
        raise RuntimeError("Process may still be active")


def check_gate(cd, closed):
    for path in ("/", "/api/auth/reissue", "/oauth2/authorization/kakao",
                 "/login/oauth2/code/kakao", "/api/auth/logout", "/ws/info"):
        if cd.edge_status(path) != (503 if closed else 200):
            raise RuntimeError("Unexpected edge admission state")
        if not closed:
            break  # Only the home page is safe to probe outside maintenance.


def fence(cd, recovery=False):
    # Stop the actual listener gracefully. A reload alone cannot prove that the
    # previous generation has finished sending its responses. Restart fenced.
    cd.atomic(cd.ADMISSION, CLOSED)
    cd.drain_edge(recovery)
    check_gate(cd, True)


def transition(cd, *, hold=False, target=None, restore=False):
    """Caller holds rolling.lock. Persistent ownership survives process exit."""
    if cd.JOURNAL.exists():
        raise RuntimeError("Resolve pending rollout before maintenance")
    if hold:
        if cd.HOLD.exists() or cd.ADMISSION.read_text() != OPEN:
            raise RuntimeError("Existing maintenance state")
        versions = [cd.status(node) for node in cd.NODES]
        old = versions[0]
        if (len(versions) != 2 or old != versions[1] or set(old) != set(cd.REPOS)
                or not all(re.fullmatch("[0-9a-f]{40}", v or "") for v in old.values())):
            raise RuntimeError("Expected two identical releases")
        for node in cd.NODES:
            cd.verify(node)
        check_gate(cd, False)
        cd.atomic(cd.HOLD, json.dumps(dict(old=old, phase="held")))
        return

    state = json.loads(cd.HOLD.read_text())
    old = state["old"]

    def mark(phase):
        state["phase"] = phase
        cd.atomic(cd.HOLD, json.dumps(state))
        print("Maintenance:", phase, flush=True)

    if restore:
        if "target" not in state:
            raise RuntimeError("No transition to restore")
        desired = old
    else:
        if (state["phase"] != "held" or not re.fullmatch("[0-9a-f]{40}", target or "")
                or target == old["backend"] or any(cd.status(n) != old for n in cd.NODES)):
            raise RuntimeError("Unexpected release or maintenance phase")
        state["target"] = target
        desired = old | {"backend": target}

    # Both versions must have been staged before closing admission.
    for node in cd.NODES:
        current = cd.status(node)
        if current["frontend"] != old["frontend"] or current["backend"] not in (
                old["backend"], state["target"]):
            raise RuntimeError("Unrecognized node release")
        for sha in (old["backend"], desired["backend"]):
            cd.ssh(node, "available", sha, old["frontend"])
    mark("closing")
    fence(cd, restore)
    mark("retiring")
    for node in cd.NODES:
        cd.ssh(node, "quiesce" if restore else "retire")
    for node in cd.NODES:
        cd.ssh(node, "quiesced" if restore else "retired")
    if restore:
        # Only after all writers have stopped. This is NOT a drain timer.
        time.sleep(11)
    check_gate(cd, True)
    mark("starting")
    for node in cd.NODES:
        cd.ssh(node, "resume", desired["backend"], desired["frontend"])
    for node in cd.NODES:
        cd.verify(node)
        if cd.status(node) != desired:
            raise RuntimeError("Unexpected activated release")
    cd.route(cd.NODES)  # Install the full upstream set with admission still shut.
    check_gate(cd, True)
    mark("opening")
    try:
        cd.atomic(cd.ADMISSION, OPEN)
        cd.route(cd.NODES)
        check_gate(cd, False)
        for node in cd.NODES:
            cd.verify(node)
        mark("restored" if restore else "switched")
    except BaseException:
        fence(cd, recovery=True)
        mark("reclosed")
        raise
    # Never release the persistent interlock automatically, even after success.

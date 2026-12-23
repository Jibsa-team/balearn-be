#!/usr/bin/env python3
"""Deploy to healthy Balearn nodes one at a time."""

import argparse
import fcntl
import json
import os
from pathlib import Path
import runpy
import signal
import socket
import subprocess
import sys
import tempfile
import time
from urllib.parse import urlsplit

import transition

ROOT = Path("/opt/balearn/cluster")
SHARED = Path("/opt/balearn/shared")
STATE = Path("/opt/balearn/cd/state")
NODES = {"green": "10.77.20.3", "blue": "10.77.20.2"}
REPOS = {"backend": "balearn-be", "frontend": "balearn-fe"}
HOST = "hmwg.balearn.o-r.kr"
ORIGIN = f"https://{HOST}:9443"
EDGE = ["docker", "compose", "--env-file", str(SHARED / ".env"), "-f", str(ROOT / "infra.compose.yml")]
UPSTREAMS = ROOT / "edge" / "upstreams.caddy"
ADMISSION = ROOT / "edge" / "admission.caddy"
HOLD = STATE / "maintenance.json"
JOURNAL = STATE / "rolling.json"
FAILED = STATE / "rolling-failed.json"


def run(*args, **kwargs):
    return subprocess.run(args, check=True, timeout=120, **kwargs)


def atomic(path, contents):
    tmp = path.with_name(f".{path.name}.tmp")
    tmp.write_text(contents, encoding="utf-8")
    tmp.replace(path)


def ssh(node, *words, **kwargs):
    return run("ssh", "-i", str(ROOT / "deploy_ed25519"),
               "-o", f"UserKnownHostsFile={ROOT / 'known_hosts'}",
               "-o", "StrictHostKeyChecking=yes", "-o", "BatchMode=yes",
               "-o", "ConnectTimeout=6", f"balearn@{NODES[node]}", *words, **kwargs)


def status(node):
    return json.loads(ssh(node, "status", capture_output=True, text=True).stdout)


def drain_edge(recovery):
    container = run(*EDGE, "ps", "--all", "-q", "edge", capture_output=True, text=True).stdout.strip()
    if not container or len(container.splitlines()) != 1:
        raise RuntimeError("Expected one edge container")
    # Let Docker wait for graceful exit without escalating to SIGKILL.
    # A client timeout must leave the transition pending for inspection.
    run("docker", "stop", "--timeout", "-1", container)
    result = run("docker", "inspect", "--format", "{{json .State}}", container, capture_output=True)
    if recovery:
        transition.inactive(json.loads(result.stdout))
    else:
        transition.stopped(json.loads(result.stdout), (0,))
    run(*EDGE, "start", "edge")
    for _ in range(20):
        try:
            if edge_status("/") == 503:
                return
        except subprocess.SubprocessError:
            pass
        time.sleep(1)
    raise RuntimeError("Maintenance listener not ready")


def edge_status(path):
    ip = os.environ["BALEARN_EDGE_IP"]
    return int(run("curl", "-sS", "--max-time", "4", "--connect-to", f"{HOST}:{urlsplit(ORIGIN).port}:{ip}:443",
                   "-o", "/dev/null", "-w", "%{http_code}", ORIGIN + path, capture_output=True).stdout)


def route(nodes):
    if not nodes:
        raise ValueError("At least one node is required")
    previous = UPSTREAMS.read_text()
    new = "".join(f"(app_{name}) {{\n    to " +
                  " ".join(f"{NODES[node]}:{port}" for node in nodes) + "\n}\n"
                  for name, port in (("backends", 8080), ("frontends", 3000)))
    atomic(UPSTREAMS, new)
    try:
        run(*EDGE, "exec", "-T", "edge", "caddy", "reload",
            "--config", "/etc/caddy/Caddyfile", "--adapter", "caddyfile",
            "--address", "unix//tmp/balearn-caddy-admin.sock")
    except Exception:
        atomic(UPSTREAMS, previous)
        raise


def curl(url, *flags):
    return run("curl", "-fsS", "--max-time", "4", *flags, url, capture_output=True).stdout


def verify(node):
    addr = NODES[node]
    for _ in range(24):
        try:
            html = curl(f"http://{addr}:3000/")
            health = json.loads(curl(f"http://{addr}:8080/actuator/health"))
            sockjs = json.loads(curl(f"http://{addr}:8080/ws/info",
                                     "-H", f"Origin: {ORIGIN}"))
            redirect = curl(f"http://{addr}:8080/oauth2/authorization/kakao", "-o", "/dev/null",
                            "-w", "%{redirect_url}")
            if ("카카오 로그인".encode() in html and health["status"] == "UP"
                    and sockjs["websocket"] and urlsplit(redirect.decode()).hostname == "kauth.kakao.com"):
                return
        except (subprocess.SubprocessError, KeyError, ValueError):
            pass
        time.sleep(2)
    raise RuntimeError(f"{node} did not become ready")


def stage_images(versions, assets, release_tools):
    for component, sha in versions.items():
        image = f"balearn-{component}:{sha}"
        if subprocess.run(["docker", "image", "inspect", image], stdout=subprocess.DEVNULL,
                          stderr=subprocess.DEVNULL).returncode:
            release_tools["load_image"](assets[component], image)
        with tempfile.TemporaryFile(dir=STATE) as archive:
            run("docker", "save", image, stdout=archive)
            for node in NODES:
                if status(node)[component] != sha:
                    archive.seek(0)
                    ssh(node, "stage", component, sha, stdin=archive)
    serve_static(versions["frontend"])


def serve_static(sha):
    container = run("docker", "create", f"balearn-frontend:{sha}", capture_output=True, text=True).stdout.strip()
    try:
        with tempfile.TemporaryDirectory(dir=STATE) as temp:
            run("docker", "cp", f"{container}:/app/.next/static/.", temp)
            directory = Path(temp)
            for asset in directory.rglob("*"):
                if asset.is_symlink():
                    raise ValueError("Unexpected static asset symlink")
                if asset.is_file():
                    target = SHARED / "static" / asset.relative_to(directory)
                    target.parent.mkdir(mode=0o755, parents=True, exist_ok=True)
                    data = asset.read_bytes()
                    if target.exists() and target.read_bytes() != data:
                        raise ValueError(f"Static asset collision: {asset.name}")
                    if not target.exists():
                        candidate = target.with_name(f".{target.name}.pending")
                        candidate.write_bytes(data)
                        candidate.chmod(0o644)
                        candidate.replace(target)
    finally:
        run("docker", "rm", container, stdout=subprocess.DEVNULL)


def replace_node(node, versions):
    peer = next(name for name in NODES if name != node)
    verify(peer)
    route([peer])
    time.sleep(35)
    ssh(node, "activate", versions["backend"], versions["frontend"])
    verify(node)
    route(NODES)
    edge_ip = os.environ["BALEARN_EDGE_IP"]
    for _ in range(3):
        html = curl(f"{ORIGIN}/", "--connect-to", f"{HOST}:9443:{edge_ip}:443")
        if "카카오 로그인".encode() not in html:
            raise RuntimeError("Public home check failed")
        time.sleep(2)
    print(f"{node}: {versions}", flush=True)


def recover(previous):
    nodes = previous["nodes"]
    first = previous["replacing"]
    for node in (first, *(node for node in nodes if node != first)):
        try:
            if status(node) == nodes[node]:
                verify(node)
                continue
        except (RuntimeError, subprocess.SubprocessError):
            pass
        replace_node(node, nodes[node])
    route(NODES)
    atomic(FAILED, json.dumps(previous["candidate"]))
    JOURNAL.unlink()


def check_interlock(prepare_only):
    if ADMISSION.read_text() != transition.OPEN:
        raise RuntimeError("Maintenance gate closed")
    if HOLD.exists() and (not prepare_only or JOURNAL.exists()):
        raise RuntimeError("Maintenance interlock held")


def interrupt_transition(signum, frame):
    raise InterruptedError("Maintenance interrupted")


def main():
    parser = argparse.ArgumentParser()
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--hold", action="store_true")
    mode.add_argument("--cutover", metavar="BACKEND_SHA")
    mode.add_argument("--restore", action="store_true")
    mode.add_argument("--prepare-only", action="store_true", help="stage images without changing traffic")
    args = parser.parse_args()
    if socket.gethostname().split(".")[0] != "balearn-infra":
        raise RuntimeError("Rollout belongs on the Balearn infrastructure VM")
    STATE.mkdir(mode=0o700, parents=True, exist_ok=True)
    with (STATE / "rolling.lock").open("w") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        if args.hold or args.cutover is not None or args.restore:
            previous_handler = signal.signal(signal.SIGTERM, interrupt_transition)
            try:
                transition.transition(sys.modules[__name__], hold=args.hold, target=args.cutover, restore=args.restore)
            finally:
                signal.signal(signal.SIGTERM, previous_handler)
            return
        check_interlock(args.prepare_only)
        if JOURNAL.exists():
            recover(json.loads(JOURNAL.read_text()))
            return
        release_tools = runpy.run_path(str(ROOT.parent / "cd" / "deploy-images.py"))
        results = {component: release_tools["latest_image"](repo) for component, repo in REPOS.items()}
        candidate = {component: result[0] for component, result in results.items()}
        assets = {component: result[1] for component, result in results.items()}
        if args.prepare_only:
            if HOLD.exists():
                state = json.loads(HOLD.read_text())
                if state["phase"] != "held" or state["old"]["frontend"] != candidate["frontend"]:
                    raise RuntimeError("Only a backend-only transition may be staged")
            if not all(assets.values()):
                raise RuntimeError("Both production images must be ready")
            stage_images(candidate, assets, release_tools)
            print(json.dumps(candidate), flush=True)
            return
        previous = {node: status(node) for node in NODES}
        if any(not all(versions.values()) for versions in previous.values()):
            raise RuntimeError("Initialize both app nodes before enabling automatic rollout")
        if all(versions == candidate for versions in previous.values()):
            return
        if FAILED.exists() and json.loads(FAILED.read_text()) == candidate:
            return
        if not all(assets.values()):
            return
        for node in NODES:
            verify(node)
        stage_images(candidate, assets, release_tools)
        try:
            for node in NODES:
                if previous[node] != candidate:
                    transaction = {"nodes": previous, "candidate": candidate, "replacing": node}
                    atomic(JOURNAL, json.dumps(transaction))
                    replace_node(node, candidate)
        except Exception:
            if JOURNAL.exists():
                recover(json.loads(JOURNAL.read_text()))
            raise
        JOURNAL.unlink()


if __name__ == "__main__":
    main()

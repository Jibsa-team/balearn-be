#!/usr/bin/env python3
"""Restrict the infrastructure VM to staging and activating Balearn images."""

import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time

import transition

ROOT = Path("/opt/balearn/cluster")
COMPONENTS = ("backend", "frontend")
SHA = re.compile(r"[a-f0-9]{40}")


def run(*args, **kwargs):
    return subprocess.run(args, check=True, timeout=120, **kwargs)


def image(component, sha):
    return f"balearn-{component}:{sha}"


def status():
    versions = {}
    for component in COMPONENTS:
        try:
            result = run("docker", "inspect", "--format", "{{.Config.Image}}",
                         f"balearn-node-{component}-1", capture_output=True, text=True)
        except subprocess.CalledProcessError as error:
            if not any(message in error.stderr.lower() for message in ("no such object", "no such container")):
                raise
            versions[component] = None
            continue
        match = re.fullmatch(fr"balearn-{component}:([a-f0-9]{{40}})", result.stdout.strip())
        if not match:
            raise ValueError(f"Unknown {component} deployment")
        versions[component] = match.group(1)
    print(json.dumps(versions), flush=True)


def available(shas):
    releases = dict(zip(COMPONENTS, shas, strict=True))
    for component, sha in releases.items():
        run("docker", "image", "inspect", image(component, sha), stdout=subprocess.DEVNULL)
    return releases


BACKEND = "balearn-node-backend-1"


def inspect_state(name):
    result = run("docker", "inspect", "--format", "{{json .State}}", name, capture_output=True)
    return json.loads(result.stdout)


def retire(stop, recovery=False):
    # The image can run Java as a child of PID 1 (sh). A plain docker stop
    # would signal only the shell and eventually force-kill the JVM.
    if stop:
        run("docker", "update", "--restart=no", BACKEND)
    state = inspect_state(BACKEND)
    if stop and state["Running"] and not state["Restarting"]:
        signal = """set -eu
set --
for proc in /proc/[0-9]*; do
    if [ "$(cat "$proc/comm" 2>/dev/null)" = java ]; then
        set -- "$@" "${proc##*/}"
    fi
done
[ "$#" -eq 1 ]
kill -TERM "$1"
"""
        try:
            run("docker", "exec", BACKEND, "sh", "-c", signal)
        except subprocess.CalledProcessError:
            if not recovery:
                raise
            # A crash may race exec. Only a verified inactive process is safe.
    if stop:
        for _ in range(75):
            state = inspect_state(BACKEND)
            if not state["Running"] and not state["Restarting"]:
                break
            time.sleep(1)
    if recovery:
        transition.inactive(state)
        policy = run("docker", "inspect", "--format", "{{.HostConfig.RestartPolicy.Name}}",
                     BACKEND, capture_output=True, text=True)
        if policy.stdout.strip() != "no":
            raise RuntimeError("Unexpected backend restart policy")
    else:
        transition.stopped(state, (0, 143))


def resume(shas):
    activate(shas)
    # Compose can reuse an already-stopped container during recovery.
    run("docker", "update", "--restart=unless-stopped", BACKEND)


def activate(shas):
    releases = available(shas)
    run("mountpoint", "-q", "/srv/balearn/media")
    values = {f"BALEARN_{component.upper()}_IMAGE": image(component, sha)
              for component, sha in releases.items()}
    compose = ["docker", "compose", "--env-file", str(ROOT / "node.env"), "-f", str(ROOT / "node.compose.yml")]
    override = ROOT / "node.observability.compose.yml"
    if override.is_file():
        compose.extend(("-f", str(override)))
    run(*compose, "up", "-d", "--no-build",
        "--pull", "never", env=os.environ | values)
    temp = ROOT / ".node.images.tmp"
    temp.write_text("".join(f"{key}={value}\n" for key, value in values.items()))
    temp.replace(ROOT / "node.images")


def main():
    if len(sys.argv) != 2:
        raise ValueError("Expected one deployment command")
    words = sys.argv[1].split()
    if words == ["status"]:
        status()
    elif len(words) == 3 and words[0] == "stage" and words[1] in COMPONENTS and SHA.fullmatch(words[2]):
        run("docker", "load", stdin=sys.stdin.buffer)
        run("docker", "image", "inspect", image(words[1], words[2]), stdout=subprocess.DEVNULL)
    elif words in (["quiesce"], ["quiesced"]):
        retire(words == ["quiesce"], recovery=True)
    elif words in (["retire"], ["retired"]):
        retire(words == ["retire"])
    elif len(words) == 3 and words[0] == "resume" and all(SHA.fullmatch(word) for word in words[1:]):
        resume(words[1:])
    elif len(words) == 3 and words[0] == "available" and all(SHA.fullmatch(word) for word in words[1:]):
        available(words[1:])
    elif len(words) == 3 and words[0] == "activate" and all(SHA.fullmatch(word) for word in words[1:]):
        activate(words[1:])
    else:
        raise ValueError("Unknown deployment command")


if __name__ == "__main__":
    main()

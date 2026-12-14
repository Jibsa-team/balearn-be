#!/usr/bin/env python3
"""Write a node_exporter textfile snapshot of local Balearn operations."""

import argparse
import os
import re
import subprocess
import time
from pathlib import Path
from tempfile import NamedTemporaryFile


def read_command(*args):
    try:
        result = subprocess.run(args, capture_output=True, text=True, timeout=5, check=True)
        return result.stdout.strip()
    except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
        return ""


def running_images():
    for component in ("backend", "frontend"):
        state = read_command(
            "docker", "inspect", "--format", "{{.State.Running}} {{.Config.Image}}",
            f"balearn-node-{component}-1",
        )
        match = re.fullmatch(rf"true balearn-{component}:([0-9a-f]{{40}})", state)
        if match:
            yield f'balearn_running_image_info{{component="{component}",revision="{match[1]}"}} 1'


def infra_status(backup_marker):
    raw = read_command(
        "systemctl", "show", "balearn-rolling.service", "-p", "Result", "-p", "ExecMainExitTimestamp",
    )
    props = dict(line.split("=", 1) for line in raw.splitlines() if "=" in line)
    finished = props.get("ExecMainExitTimestamp")
    if finished:
        epoch = read_command("date", "-d", finished, "+%s")
        if epoch.isdecimal() and "Result" in props:
            yield f"balearn_rollout_last_run_unixtime {epoch}"
            yield f"balearn_rollout_last_success {int(props['Result'] == 'success')}"
    if backup_marker.is_file():
        backup = backup_marker.read_text(encoding="ascii").strip()
        if backup.isascii() and backup.isdecimal() and 0 < int(backup) <= time.time():
            yield f"balearn_backup_last_success_unixtime {backup}"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--role", choices=["node", "infra"], required=True)
    parser.add_argument("--output", type=Path, required=True, help="A node_exporter textfile directory")
    parser.add_argument("--backup-marker", type=Path, default=Path("/var/lib/balearn-observability/backup-success"))
    args = parser.parse_args()
    metrics = running_images() if args.role == "node" else infra_status(args.backup_marker)
    content = "".join(f"{line}\n" for line in metrics)
    with NamedTemporaryFile(mode="w", encoding="ascii", dir=args.output, prefix=".balearn-", delete=False) as pending:
        temporary = Path(pending.name)
        pending.write(content)
    try:
        os.chmod(temporary, 0o644)
        temporary.replace(args.output / "balearn.prom")
    finally:
        temporary.unlink(missing_ok=True)


if __name__ == "__main__":
    main()

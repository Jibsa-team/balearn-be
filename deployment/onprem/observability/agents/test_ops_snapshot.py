import runpy
import sys
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch


class BackupSnapshotTests(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.marker = self.root / "backup-success"
        self.output = self.root / "balearn.prom"
        self.main = runpy.run_path(str(Path(__file__).with_name("ops-snapshot.py")))["main"]

    def collect(self):
        args = ["ops-snapshot.py", "--role", "infra", "--output", str(self.root),
                "--backup-marker", str(self.marker)]
        command = "Result=success\nExecMainExitTimestamp=Thu 2026-12-17 01:04:25 UTC"
        with patch.object(sys, "argv", args), patch.dict(
            self.main.__globals__, read_command=lambda *a: command if a[0] == "systemctl" else "1797469465"
        ):
            self.main()
        result = self.output.read_text()
        self.assertIn("balearn_rollout_last_success 1\n", result)
        return result

    def test_valid_and_missing(self):
        self.assertNotIn("balearn_backup_", self.collect())
        self.marker.write_bytes(b"1700000000\n")
        self.assertIn("balearn_backup_last_success_unixtime 1700000000\n", self.collect())
        self.marker.unlink()
        self.assertNotIn("balearn_backup_", self.collect())

    def test_bad_marker_replaces_stale_success(self):
        for value in (b"\xff", b"1" * 5000, b"0", b"9999999999", b"1700000000\n2", b""):
            with self.subTest(size=len(value)):
                self.output.write_text("balearn_backup_last_success_unixtime 1700000000\n")
                self.marker.write_bytes(value)
                self.assertNotIn("balearn_backup_", self.collect())

    def test_read_error_does_not_block_rollout_metrics(self):
        self.marker.write_bytes(b"1700000000")
        original = Path.open

        def restricted(path, *args, **kwargs):
            if path == self.marker:
                raise PermissionError()
            return original(path, *args, **kwargs)

        with patch.object(Path, "open", restricted):
            self.assertNotIn("balearn_backup_", self.collect())


if __name__ == "__main__":
    unittest.main()

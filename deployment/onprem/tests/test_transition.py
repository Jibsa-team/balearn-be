"""Run with python -m unittest discover -s deployment/onprem/tests."""

import importlib.util
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

CLUSTER = Path(__file__).resolve().parents[1] / "cluster"
sys.path.insert(0, str(CLUSTER))
import transition as tx


class Cluster:
    REPOS = ("backend", "frontend")
    NODES = ("a", "b")
    old, new = "a" * 40, "b" * 40

    def __init__(self, root):
        self.HOLD = root / "held"
        self.ADMISSION = root / "admission"
        self.JOURNAL = root / "journal"
        self.ADMISSION.write_text(tx.OPEN)
        self.running = dict.fromkeys(self.NODES, True)
        self.images = dict.fromkeys(self.NODES, self.old)
        self.closed = False
        self.fail = None
        self.events = []

    def event(self, name):
        self.events.append(name)
        if name == self.fail:
            raise RuntimeError(name)

    def atomic(self, path, data):
        path.write_text(data)

    def status(self, node):
        return dict(backend=self.images[node], frontend="c" * 40)

    def verify(self, node):
        assert self.running[node]
        self.event("verify-" + node)

    def edge_status(self, path):
        return 503 if self.closed else 200

    def drain_edge(self, recovery):
        assert self.ADMISSION.read_text() == tx.CLOSED
        self.closed = True
        self.event("drain")

    def ssh(self, node, command, *args):
        self.event(command + "-" + node)
        if command != "available":
            assert self.closed
        if command in ("retire", "quiesce"):
            self.running[node] = False
        elif command in ("retired", "quiesced"):
            assert not any(self.running.values())
        elif command == "resume":
            assert all(not active or self.images[n] == args[0] for n, active in self.running.items())
            self.images[node] = args[0]
            self.running[node] = True

    def route(self, nodes):
        assert self.closed and tuple(nodes) == self.NODES
        if self.ADMISSION.read_text() == tx.CLOSED:
            self.event("route")
            return
        assert len(set(self.images.values())) == 1 and all(self.running.values())
        self.closed = False
        self.event("reload")


class TransitionTest(unittest.TestCase):
    def cluster(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        c = Cluster(Path(tmp.name))
        tx.transition(c, hold=True)
        c.events.clear()
        return c

    def test_both_directions_keep_interlock(self):
        c = self.cluster()
        tx.transition(c, target=c.new)
        self.assertLess(c.events.index("retired-b"), c.events.index("resume-a"))
        self.assertEqual(set(c.images.values()), {c.new})
        self.assertFalse(c.closed)
        with patch.object(tx.time, "sleep") as wait:
            tx.transition(c, restore=True)
            wait.assert_called_once_with(11)
        self.assertEqual(set(c.images.values()), {c.old})
        self.assertEqual(json.loads(c.HOLD.read_text())["phase"], "restored")

    def test_refuse_duplicate_or_unexpected_start(self):
        c = self.cluster()
        for options in (dict(hold=True), dict(target=c.old), dict(target="bad"), dict(restore=True)):
            with self.assertRaises(RuntimeError):
                tx.transition(c, **options)
        c.JOURNAL.touch()
        with self.assertRaises(RuntimeError):
            tx.transition(c, target=c.new)
        self.assertEqual(c.events, [])

    def test_failures_never_roll_back_or_split_traffic(self):
        for step in ("drain", "retire-b", "retired-a", "resume-b", "verify-a", "route", "reload"):
            with self.subTest(step=step):
                c = self.cluster()
                c.fail = step
                with self.assertRaisesRegex(RuntimeError, step):
                    tx.transition(c, target=c.new)
                self.assertTrue(c.closed)
                self.assertEqual(c.ADMISSION.read_text(), tx.CLOSED)
                self.assertTrue(c.HOLD.exists())
                if step in ("drain", "retire-b", "retired-a"):
                    self.assertNotIn("resume-a", c.events)
                with self.assertRaises(RuntimeError):
                    tx.transition(c, target=c.new)

    def test_no_automatic_recovery_of_partial_activation(self):
        c = self.cluster()
        c.fail = "resume-b"
        with self.assertRaises(RuntimeError):
            tx.transition(c, target=c.new)
        c.fail = None
        with patch.object(tx.time, "sleep"):
            tx.transition(c, restore=True)
        self.assertFalse(c.closed)
        self.assertEqual(set(c.images.values()), {c.old})

    def test_wrong_image_or_bad_gate_blocks(self):
        c = self.cluster()
        with patch.object(c, "edge_status", return_value=200), self.assertRaises(RuntimeError):
            tx.transition(c, target=c.new)
        self.assertNotIn("retire-a", c.events)
        c = self.cluster()
        with patch.object(c, "status", return_value=c.status("a")), self.assertRaises(RuntimeError):
            tx.transition(c, target=c.new)
        self.assertTrue(c.closed)

    def test_recovery_excludes_any_live_or_restarting_process(self):
        state = dict(Status="exited", Running=False, Restarting=False, Paused=False,
                     Pid=0, OOMKilled=True, ExitCode=137, Error="crash")
        tx.inactive(state)
        for bad in (dict(Pid=7), dict(Running=True), dict(Restarting=True),
                    dict(Paused=True), dict(Status="restarting")):
            with self.assertRaises(RuntimeError):
                tx.inactive(state | bad)
        c = self.cluster()
        tx.transition(c, target=c.new)
        c.fail = "quiesced-b"
        with self.assertRaises(RuntimeError):
            tx.transition(c, restore=True)
        self.assertTrue(c.closed)
        self.assertEqual(c.events[-1], "quiesced-b")

    def test_interrupt_opening_recloses(self):
        c = self.cluster()
        with patch.object(c, "route", side_effect=[None, KeyboardInterrupt()]):
            with self.assertRaises(KeyboardInterrupt):
                tx.transition(c, target=c.new)
        self.assertTrue(c.closed)
        self.assertEqual(json.loads(c.HOLD.read_text())["phase"], "reclosed")

    def test_reject_unclean_exit(self):
        state = dict(Status="exited", Running=False, OOMKilled=False, Error="", ExitCode=0)
        for bad in (dict(Running=True), dict(ExitCode=137), dict(OOMKilled=True), dict(Error="error")):
            with self.assertRaises(RuntimeError):
                tx.stopped(state | bad, (0, 143))

    @unittest.skipUnless(sys.platform.startswith("linux"), "Linux deployment host")
    def test_timer_cannot_bypass_maintenance(self):
        spec = importlib.util.spec_from_file_location("rolling", CLUSTER / "rolling-cd.py")
        rolling = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(rolling)
        c = self.cluster()
        with patch.multiple(rolling, HOLD=c.HOLD, ADMISSION=c.ADMISSION, JOURNAL=c.JOURNAL):
            with self.assertRaisesRegex(RuntimeError, "interlock"):
                rolling.check_interlock(False)
            rolling.check_interlock(True)
            c.JOURNAL.touch()
            with self.assertRaisesRegex(RuntimeError, "interlock"):
                rolling.check_interlock(True)
            c.ADMISSION.write_text(tx.CLOSED)
            with self.assertRaisesRegex(RuntimeError, "gate closed"):
                rolling.check_interlock(False)

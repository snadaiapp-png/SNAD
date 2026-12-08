#!/usr/bin/env python3
"""Deterministic budget checks plus a real subprocess deadline test."""
import os
import sys
import subprocess
import tempfile
import time
import unittest
from pathlib import Path
from unittest.mock import patch

from g1_recovery_metrics import MIB, FIXTURE_LIMITS, Measurements, MetricsError, supervise, stop_process
from g1_recovery_cleanup import group_live


class MetricsTests(unittest.TestCase):
    def setUp(self):
        self.limits = dict(FIXTURE_LIMITS, max_rehearsal_seconds=10)
        self.measurements = Measurements(self.limits, 0.0)

    def test_measured_max_and_min_and_total(self):
        for now, available, used in ((0, 5000*MIB, None), (1, 4000*MIB, 32*MIB),
                                      (2, 3000*MIB, 64*MIB), (3, 4500*MIB, None)):
            self.measurements.observe(now, available, used)
        r = self.measurements.report()
        self.assertEqual(r["elapsed_seconds"], 3)
        self.assertEqual(r["host_min_available_bytes_sampled"], 3000*MIB)
        self.assertEqual(r["tmpfs_peak_used_bytes_sampled"], 64*MIB)
        self.assertEqual(r["tmpfs_sample_count"], 2)
        self.assertFalse(r["business_rto_certified"])
        self.assertFalse(r["durable_rpo_certified"])
        self.assertFalse(r["continuous_peak_certified"])

    def test_memory_floor(self):
        with self.assertRaisesRegex(MetricsError, "RECOVERY_HOST_MEMORY_FLOOR_BREACHED"):
            self.measurements.observe(1, self.limits["min_host_available_bytes"]-1)

    def test_tmpfs_budget(self):
        with self.assertRaisesRegex(MetricsError, "RECOVERY_TMPFS_USAGE_LIMIT_EXCEEDED"):
            self.measurements.observe(1, 5000*MIB, self.limits["max_tmpfs_used_bytes"]+1)

    def test_deadline(self):
        with self.assertRaisesRegex(MetricsError, "RECOVERY_REHEARSAL_DEADLINE_EXCEEDED"):
            self.measurements.observe(11, 5000*MIB)

    def test_sample_gap_rejected(self):
        self.measurements.observe(0, 5000*MIB)
        with self.assertRaisesRegex(MetricsError, "RECOVERY_METRICS_SAMPLE_GAP_EXCEEDED"):
            self.measurements.observe(3, 5000*MIB)

    def test_real_orphan_worker_group_terminated(self):
        # A child remains in the worker's process group after its leader exits.
        # The marker proves the descendant actually started before leader exit.
        with tempfile.TemporaryDirectory() as d:
            marker = Path(d) / "started"
            code = ("import pathlib,subprocess,sys,time;"
                    "subprocess.Popen([sys.executable,'-c',"
                    "'import pathlib,sys,time;pathlib.Path(sys.argv[1]).touch();time.sleep(30)',sys.argv[1]]);"
                    "deadline=time.monotonic()+5\n"
                    "while not pathlib.Path(sys.argv[1]).exists() and time.monotonic()<deadline: time.sleep(.02)\n")
            p = subprocess.Popen([sys.executable, "-c", code, str(marker)], start_new_session=True)
            try:
                p.wait(timeout=8)
                self.assertTrue(marker.exists())
                self.assertTrue(group_live(p.pid))
            finally:
                stop_process(p)
            self.assertFalse(group_live(p.pid))

    def test_no_mount_samples_cannot_pass(self):
        self.measurements.observe(0, 5000*MIB)
        self.measurements.observe(1, 5000*MIB)
        with self.assertRaisesRegex(MetricsError, "RECOVERY_METRICS_INSUFFICIENT_SAMPLES"):
            self.measurements.report()

    def test_real_process_deadline(self):
        # Host probe is stubbed here because unit tests run before swapoff.
        # The subprocess is real, not mocked. It must not reach its marker.
        with tempfile.TemporaryDirectory() as d, patch("g1_recovery_metrics.host_sample", return_value=5000*MIB):
            control = Path(d)
            marker = control / "finished"
            limits = dict(self.limits, max_rehearsal_seconds=0.4)
            start = time.monotonic()
            with self.assertRaisesRegex(MetricsError, "RECOVERY_REHEARSAL_DEADLINE_EXCEEDED"):
                supervise([sys.executable, "-c",
                           "import sys,time,pathlib; time.sleep(5); pathlib.Path(sys.argv[1]).touch()",
                           str(marker)], control, limits, dict(os.environ))
            self.assertLess(time.monotonic()-start, 4)
            self.assertFalse(marker.exists())

    def test_real_nonzero_child_cannot_pass(self):
        with tempfile.TemporaryDirectory() as d, patch("g1_recovery_metrics.host_sample", return_value=5000*MIB):
            with self.assertRaisesRegex(MetricsError, "RECOVERY_MONITORED_CHILD_FAILED"):
                supervise([sys.executable, "-c", "raise SystemExit(7)"],
                          Path(d), self.limits, dict(os.environ))


if __name__ == "__main__":
    unittest.main(verbosity=2)

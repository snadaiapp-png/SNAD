#!/usr/bin/env python3
"""Supervise the entire protected provision/restore/verify/teardown lifecycle.

Measurements are runner-wide MemAvailable and sampled tmpfs allocation,
not per-process RSS or a physical peak guarantee. The mount has its own
hard size cap. No raw row data, endpoint or credential is recorded here.
"""
import json
import os
import re
import signal
import subprocess
import sys
import tempfile
import time
from pathlib import Path

from g1_recovery_policy import load_policy, utc

MIB = 1024 * 1024
INTERVAL = 0.1
FIXTURE_LIMITS = {
    "tmpfs_mib": 512, "max_tmpfs_used_bytes": 480 * MIB,
    "min_host_available_bytes": 2048 * MIB, "max_rehearsal_seconds": 180,
}


class MetricsError(Exception):
    pass


def require(ok, token):
    if not ok:
        raise MetricsError(token)


def host_sample():
    values = {}
    for line in Path("/proc/meminfo").read_text().splitlines():
        key, _, value = line.partition(":")
        if key in ("MemAvailable", "SwapTotal"):
            fields = value.split()
            require(len(fields) == 2 and fields[1] == "kB" and fields[0].isdigit(),
                    "RECOVERY_METRICS_MEMINFO_INVALID")
            values[key] = int(fields[0]) * 1024
    require(set(values) == {"MemAvailable", "SwapTotal"},
            "RECOVERY_METRICS_MEMINFO_MISSING")
    require(len(Path("/proc/swaps").read_text().splitlines()) == 1
            and values["SwapTotal"] == 0, "RECOVERY_METRICS_SWAP_ACTIVE")
    return values["MemAvailable"]


def mount_sample(root, limits):
    if not os.path.ismount(root):
        return None
    try:
        stat = os.statvfs(root)
    except FileNotFoundError:
        return None
    if not os.path.ismount(root):
        return None
    capacity = stat.f_blocks * stat.f_frsize
    used = (stat.f_blocks - stat.f_bfree) * stat.f_frsize
    require(capacity == limits["tmpfs_mib"] * MIB and 0 <= used <= capacity,
            "RECOVERY_METRICS_MOUNT_CAPACITY_MISMATCH")
    return used


class Measurements:
    def __init__(self, limits, start):
        self.limits = limits
        self.start = start
        self.samples = 0
        self.mount_samples = 0
        self.peak = 0
        self.minimum = None
        self.last = start
        self.max_gap = 0.0

    def observe(self, now, available, used=None):
        require(now >= self.last, "RECOVERY_METRICS_CLOCK_INVALID")
        self.max_gap = max(self.max_gap, now - self.last)
        self.last = now
        self.samples += 1
        self.minimum = available if self.minimum is None else min(self.minimum, available)
        require(now - self.start <= self.limits["max_rehearsal_seconds"],
                "RECOVERY_REHEARSAL_DEADLINE_EXCEEDED")
        require(available >= self.limits["min_host_available_bytes"],
                "RECOVERY_HOST_MEMORY_FLOOR_BREACHED")
        if used is not None:
            self.mount_samples += 1
            self.peak = max(self.peak, used)
            require(used <= self.limits["max_tmpfs_used_bytes"],
                    "RECOVERY_TMPFS_USAGE_LIMIT_EXCEEDED")

    def report(self):
        require(self.samples >= 2 and self.mount_samples >= 1,
                "RECOVERY_METRICS_INSUFFICIENT_SAMPLES")
        return {
            "scope": "PROVISION_THROUGH_VERIFIED_TEARDOWN",
            "elapsed_seconds": round(self.last - self.start, 6),
            "elapsed_limit_seconds": self.limits["max_rehearsal_seconds"],
            "host_min_available_bytes_sampled": self.minimum,
            "host_min_available_bytes_limit": self.limits["min_host_available_bytes"],
            "tmpfs_peak_used_bytes_sampled": self.peak,
            "tmpfs_used_bytes_limit": self.limits["max_tmpfs_used_bytes"],
            "tmpfs_hard_capacity_bytes": self.limits["tmpfs_mib"] * MIB,
            "sample_count": self.samples, "tmpfs_sample_count": self.mount_samples,
            "requested_sample_interval_seconds": INTERVAL,
            "max_observed_sample_gap_seconds": round(self.max_gap, 6),
            "all_observed_samples_within_limits": True,
            "continuous_peak_certified": False,
            "per_process_memory_measured": False,
            "business_rto_certified": False, "durable_rpo_certified": False,
        }


def stop_process(p):
    if p.poll() is not None:
        return
    # Ask the shell to run its normal cleanup. Never certify forced cleanup.
    p.terminate()
    try:
        p.wait(timeout=12)
    except subprocess.TimeoutExpired:
        try:
            os.killpg(p.pid, signal.SIGTERM)
        except (ProcessLookupError, PermissionError):
            pass
        try:
            p.wait(timeout=5)
        except subprocess.TimeoutExpired:
            try:
                os.killpg(p.pid, signal.SIGKILL)
            except (ProcessLookupError, PermissionError):
                pass
            p.kill()
            p.wait()


def supervise(command, control, limits, env, expiry=None):
    measurements = Measurements(limits, time.monotonic())
    measurements.observe(time.monotonic(), host_sample())
    child = subprocess.Popen(command, env=env, start_new_session=True)
    root = None
    try:
        while True:
            marker = control / "mount"
            if root is None and marker.is_file():
                value = marker.read_text().strip()
                require(re.fullmatch(r"/tmp/g1-target\.[A-Za-z0-9]{8}", value),
                        "RECOVERY_METRICS_ROOT_INVALID")
                root = Path(value)
                require(root.stat().st_uid == os.getuid() and os.path.ismount(root),
                        "RECOVERY_METRICS_ROOT_NOT_MOUNTED")
                used = mount_sample(root, limits)
                require(used is not None, "RECOVERY_METRICS_ROOT_NOT_MOUNTED")
                measurements.observe(time.monotonic(), host_sample(), used)
                (control / "ready").touch(exist_ok=False)
            if expiry is not None:
                from datetime import datetime, timezone
                require(datetime.now(timezone.utc) < expiry, "RECOVERY_POLICY_EXPIRED_DURING_RUN")
            used = mount_sample(root, limits) if root is not None else None
            measurements.observe(time.monotonic(), host_sample(), used)
            rc = child.poll()
            if rc is not None:
                require(rc == 0, "RECOVERY_MONITORED_CHILD_FAILED")
                require(root is not None and not root.exists(),
                        "RECOVERY_MONITORED_ROOT_REMAINS")
                return measurements.report()
            time.sleep(INTERVAL)
    finally:
        stop_process(child)


def main():
    require(len(sys.argv) == 3, "RECOVERY_METRICS_ARGUMENTS_INVALID")
    output = Path(sys.argv[1]).absolute()
    mode = sys.argv[2]
    require(not output.exists(), "RECOVERY_METRICS_OUTPUT_EXISTS")
    require(mode in ("isolation-preflight", "authorized-production-rehearsal"),
            "RECOVERY_METRICS_MODE_INVALID")
    require(not os.environ.get("G1_RECOVERY_METRICS_CONTROL"), "RECOVERY_METRICS_CONTEXT_PREEXISTS")
    if mode == "authorized-production-rehearsal":
        policy, _ = load_policy()
        limits = policy
        expiry = utc(policy["expires"])
    else:
        require(os.environ.get("GITHUB_EVENT_NAME") == "pull_request",
                "RECOVERY_METRICS_FIXTURE_CONTEXT_INVALID")
        for key in ("G1_RECOVERY_READONLY_DATABASE_URL", "PRODUCTION_DATABASE_URL",
                    "G1_SOURCE_DATABASE_URL", "G1_TARGET_DATABASE_URL", "G1_RECOVERY_POLICY_B64",
                    "ISOLATED_RESTORE_DATABASE_URL"):
            require(not os.environ.get(key), "RECOVERY_METRICS_FIXTURE_SECRET_PRESENT")
        limits = FIXTURE_LIMITS
        expiry = None
    script = Path(__file__).resolve().with_name("g1_provision_protected_pg17.sh")
    os.umask(0o077)
    with tempfile.TemporaryDirectory(prefix="g1-metrics-", dir="/tmp") as folder:
        control = Path(folder)
        env = dict(os.environ, G1_RECOVERY_METRICS_CONTROL=folder)
        child_report = control / "child.json"
        metrics = supervise(["bash", str(script), str(child_report), mode],
                            control, limits, env, expiry)
        result = json.loads(child_report.read_text())
        require(result.get("result") == "PASS_NOT_G1_CERTIFIED" and
                result.get("target_shutdown_storage_removal_firewall_account_cleanup_verified") is True,
                "RECOVERY_METRICS_CHILD_EVIDENCE_INVALID")
        if mode == "authorized-production-rehearsal":
            load_policy()  # authorization must survive verified teardown
        result["lifecycle_metrics"] = metrics
        result["rto"] = "MEASURED_REHEARSAL_NOT_BUSINESS_RTO_CERTIFIED"
        result["rpo"] = "NOT_DURABLE_RPO_CERTIFIED"
        with output.open("x") as stream:
            json.dump(result, stream, indent=2)
        print("RECOVERY_MONITORED_LIFECYCLE_AND_LIMITS=PASS_NOT_G1_CERTIFIED")


def interrupted(signum, frame):
    raise MetricsError("RECOVERY_METRICS_INTERRUPTED")


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, interrupted)
    signal.signal(signal.SIGINT, interrupted)
    try:
        main()
    except MetricsError as exc:
        raise SystemExit(str(exc)) from None
    except (Exception, SystemExit):
        raise SystemExit("RECOVERY_METRICS_FAILED_CLOSED") from None

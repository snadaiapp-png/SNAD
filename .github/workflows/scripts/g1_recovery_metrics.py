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
import g1_recovery_cleanup as lifecycle
import time
from pathlib import Path

from g1_recovery_policy import load_policy, utc

MIB = 1024 * 1024
INTERVAL = 0.1
MAX_SAMPLE_GAP = 2.0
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
        require(now - self.start <= self.limits["max_rehearsal_seconds"],
                "RECOVERY_REHEARSAL_DEADLINE_EXCEEDED")
        gap = now - self.last
        require(gap <= MAX_SAMPLE_GAP, "RECOVERY_METRICS_SAMPLE_GAP_EXCEEDED")
        self.max_gap = max(self.max_gap, gap)
        self.last = now
        self.samples += 1
        self.minimum = available if self.minimum is None else min(self.minimum, available)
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
            "max_permitted_sample_gap_seconds": MAX_SAMPLE_GAP,
            "all_observed_samples_within_limits": True,
            "continuous_peak_certified": False,
            "per_process_memory_measured": False,
            "business_rto_certified": False, "durable_rpo_certified": False,
        }


def stop_process(p):
    # Never assume the leader's exit means its process group is gone.
    p.poll()
    for sig in (signal.SIGTERM, signal.SIGKILL):
        if not lifecycle.group_live(p.pid):
            break
        try:
            os.killpg(p.pid, sig)
        except ProcessLookupError:
            pass
        end = time.monotonic() + 1
        while lifecycle.group_live(p.pid) and time.monotonic() < end:
            p.poll()
            time.sleep(0.05)
    if p.poll() is None:
        p.wait(timeout=2)
    # Privileged/detached target processes are checked by journal rescue.
    require(not lifecycle.group_live(p.pid), "RECOVERY_WORKER_GROUP_REMAINS")


def mount_identity(root):
    found = []
    for line in Path("/proc/self/mountinfo").read_text().splitlines():
        parts = line.split()
        if len(parts) > 7 and parts[4] == str(root):
            sep = parts.index("-")
            require(parts[sep+1] == "tmpfs", "RECOVERY_METRICS_MOUNT_TYPE_CHANGED")
            flags = set(parts[5].split(",")) | set(parts[sep+3].split(","))
            require({"nodev", "nosuid", "noexec", "noswap"} <= flags,
                    "RECOVERY_METRICS_MOUNT_FLAGS_CHANGED")
            found.append(parts[0])
    require(len(found) <= 1, "RECOVERY_METRICS_OVERMOUNT_DETECTED")
    return found[0] if found else None


def supervise(command, control, limits, env, expiry=None):
    measurements = Measurements(limits, time.monotonic())
    measurements.observe(time.monotonic(), host_sample())
    child = subprocess.Popen(command, env=env, start_new_session=True)
    root = None
    mount_id = None
    try:
        if (control / 'plan.json').is_file():
            lifecycle.register_worker(control, child.pid)
        while True:
            marker = control / "mount"
            if root is None and marker.is_file():
                value = marker.read_text().strip()
                require(re.fullmatch(r"/tmp/g1-target\.[A-Za-z0-9]{8}", value),
                        "RECOVERY_METRICS_ROOT_INVALID")
                root = Path(value)
                require(root.stat().st_uid == os.getuid() and os.path.ismount(root),
                        "RECOVERY_METRICS_ROOT_NOT_MOUNTED")
                mount_id = mount_identity(root)
                require(mount_id is not None, "RECOVERY_METRICS_ROOT_NOT_MOUNTED")
                if (control / "plan.json").exists():
                    require(root == lifecycle.plan(control)[0], "RECOVERY_METRICS_ROOT_PLAN_MISMATCH")
                used = mount_sample(root, limits)
                require(used is not None, "RECOVERY_METRICS_ROOT_NOT_MOUNTED")
                measurements.observe(time.monotonic(), host_sample(), used)
                (control / "ready").touch(exist_ok=False)
            if expiry is not None:
                from datetime import datetime, timezone
                require(datetime.now(timezone.utc) < expiry, "RECOVERY_POLICY_EXPIRED_DURING_RUN")
            used = mount_sample(root, limits) if root is not None else None
            if root is not None:
                current_mount = mount_identity(root)
                if current_mount is None or used is None:
                    require((control / "unmounting").is_file(), "RECOVERY_METRICS_UNEXPECTED_UNMOUNT")
                else:
                    require(current_mount == mount_id, "RECOVERY_METRICS_MOUNT_REPLACED")
            measurements.observe(time.monotonic(), host_sample(), used)
            rc = child.poll()
            if rc is not None:
                require(rc == 0, "RECOVERY_MONITORED_CHILD_FAILED")
                require(not lifecycle.group_live(child.pid), "RECOVERY_WORKER_GROUP_REMAINS")
                require(root is not None and not root.exists(),
                        "RECOVERY_MONITORED_ROOT_REMAINS")
                require((control / "cleanup-verified").is_file(), "RECOVERY_CLEANUP_NOT_VERIFIED")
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
        require(not os.environ.get("G1_RECOVERY_TEST_PAUSE"), "RECOVERY_FAULT_INJECTION_FORBIDDEN")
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
    control = lifecycle.control_path()
    require(not control.exists(), "RECOVERY_METRICS_PENDING_JOURNAL")
    try:
        lifecycle.create_plan(control)
        env = dict(os.environ, G1_RECOVERY_METRICS_CONTROL=str(control))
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
        # Independently confirm journal resource absence before publishing.
        lifecycle.cleanup(control)
        lifecycle.remove_control(control)
        with output.open("x") as stream:
            json.dump(result, stream, indent=2, allow_nan=False)
        print("RECOVERY_MONITORED_LIFECYCLE_AND_LIMITS=PASS_NOT_G1_CERTIFIED")
    except BaseException:
        # No PASS on interruption, even if emergency cleanup succeeds.
        # Journal survives if cleanup cannot be proved; workflow has rescue.
        if control.exists():
            try:
                lifecycle.rescue()
            except (Exception, SystemExit):
                print("RECOVERY_EMERGENCY_CLEANUP_UNVERIFIED", file=sys.stderr)
        raise


def interrupted(signum, frame):
    raise MetricsError("RECOVERY_METRICS_INTERRUPTED")


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, interrupted)
    signal.signal(signal.SIGINT, interrupted)
    try:
        main()
    except (MetricsError, lifecycle.CleanupError) as exc:
        raise SystemExit(str(exc)) from None
    except (Exception, SystemExit):
        raise SystemExit("RECOVERY_METRICS_FAILED_CLOSED") from None

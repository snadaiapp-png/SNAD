#!/usr/bin/env python3
"""Real hosted-runner fault injection. No production connection or data.

Pause only after the isolated PG17 postmaster, account and firewall exist.
Exercise SIGTERM, worker SIGKILL, supervisor SIGKILL followed by explicit
rescue. A killed VM/runner cannot execute any of these cleanup steps.
"""
import json
import os
import pwd
import signal
import subprocess
import sys
import tempfile
import time
from pathlib import Path

import g1_recovery_cleanup as lifecycle

HERE = Path(__file__).resolve().parent


def require(ok, token):
    if not ok:
        raise SystemExit(token)


def wait_ready(control, process):
    deadline = time.monotonic() + 35
    while not (control / "fault-ready").is_file():
        require(process.poll() is None and time.monotonic() < deadline,
                "RECOVERY_FAULT_FIXTURE_NOT_READY")
        time.sleep(0.1)


def case(kind):
    control = lifecycle.control_path()
    require(not control.exists(), "RECOVERY_FAULT_PENDING_JOURNAL")
    with tempfile.TemporaryDirectory(prefix="g1-fault-test-") as d:
        output = Path(d) / "success.json"
        with (Path(d) / "run.log").open("w") as log:
            env = dict(os.environ, G1_RECOVERY_TEST_PAUSE="1")
            supervisor = subprocess.Popen([sys.executable, str(HERE / "g1_recovery_metrics.py"),
                                           str(output), "isolation-preflight"],
                                          env=env, stdout=log, stderr=log)
            root = account = uid = None
            try:
                wait_ready(control, supervisor)
                root, account = lifecycle.plan(control)
                uid = pwd.getpwnam(account).pw_uid
                require(root.is_mount() and lifecycle.target_processes(uid)
                        and len(list(lifecycle.firewall_rules(uid))) == 3,
                        "RECOVERY_FAULT_PRECONDITION_MISSING")
                worker = json.loads((control / "worker.json").read_text())["pid"]
                if kind == "supervisor-term":
                    supervisor.send_signal(signal.SIGTERM)
                elif kind == "worker-kill":
                    os.kill(worker, signal.SIGKILL)
                elif kind == "supervisor-kill":
                    supervisor.kill()
                else:
                    raise SystemExit("RECOVERY_FAULT_CASE_INVALID")
                require(supervisor.wait(timeout=45) != 0, "RECOVERY_FAULT_FALSE_SUCCESS")
                if kind == "supervisor-kill":
                    # Simulate the separate always() workflow rescue step
                    # while the disposable VM is still alive.
                    lifecycle.rescue()
                require(not output.exists(), "RECOVERY_FAULT_SUCCESS_ARTIFACT_PRESENT")
                require(not control.exists(), "RECOVERY_FAULT_JOURNAL_REMAINS")
                require(not root.exists() and not root.is_mount(), "RECOVERY_FAULT_MOUNT_REMAINS")
                require(not lifecycle.target_processes(uid), "RECOVERY_FAULT_TARGET_UID_LIVE")
                require(not list(lifecycle.firewall_rules(uid)), "RECOVERY_FAULT_FIREWALL_REMAINS")
                try:
                    pwd.getpwnam(account)
                except KeyError:
                    pass
                else:
                    raise SystemExit("RECOVERY_FAULT_ACCOUNT_REMAINS")
                require(not lifecycle.group_live(worker), "RECOVERY_FAULT_WORKER_GROUP_REMAINS")
            finally:
                if supervisor.poll() is None:
                    supervisor.terminate()
                    try:
                        supervisor.wait(timeout=20)
                    except subprocess.TimeoutExpired:
                        supervisor.kill()
                        supervisor.wait(timeout=5)
                if control.exists():
                    lifecycle.rescue()
        print("RECOVERY_FAULT_" + kind.upper().replace("-", "_") + "_CLEANUP=PASS")


def main():
    require(os.environ.get("GITHUB_EVENT_NAME") == "pull_request", "RECOVERY_FAULT_CONTEXT_INVALID")
    for key in ("G1_RECOVERY_READONLY_DATABASE_URL", "PRODUCTION_DATABASE_URL",
                "G1_SOURCE_DATABASE_URL", "G1_TARGET_DATABASE_URL",
                "G1_RECOVERY_POLICY_B64", "ISOLATED_RESTORE_DATABASE_URL"):
        require(not os.environ.get(key), "RECOVERY_FAULT_SECRET_PRESENT")
    for kind in ("supervisor-term", "worker-kill", "supervisor-kill"):
        case(kind)
    print("RECOVERY_REAL_SIGNAL_AND_CRASH_TESTS=PASS_NOT_G1_CERTIFIED")


if __name__ == "__main__":
    main()

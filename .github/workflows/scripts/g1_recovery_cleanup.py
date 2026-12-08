#!/usr/bin/env python3
"""Runner-local recovery journal and bounded cleanup; no source credentials.

The journal is private to the runner and exists before any privileged mutation.
Only a fresh GitHub-hosted job may use it. It is not a provider custody or
secure erase attestation. Never remove egress restrictions while the dedicated
target UID still has live processes.
"""
import json
import os
import pwd
import re
import secrets
import signal
import stat
import subprocess
import sys
import time
from pathlib import Path

ROOT_RE = re.compile(r"/tmp/g1-target\.[a-f0-9]{8}")
ACCOUNT_RE = re.compile(r"g1pg[a-f0-9]{12}")
ENV = {"PATH": "/usr/sbin:/usr/bin:/sbin:/bin", "LC_ALL": "C"}


class CleanupError(Exception):
    pass


def require(condition, token):
    if not condition:
        raise CleanupError(token)


def control_path():
    require(os.environ.get("GITHUB_ACTIONS") == "true"
            and os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted"
            and os.environ.get("RUNNER_OS") == "Linux"
            and os.environ.get("GITHUB_REPOSITORY") == "snadaiapp-png/SNAD"
            and os.getuid() != 0, "RECOVERY_CLEANUP_CONTEXT_INVALID")
    run, attempt = os.environ.get("GITHUB_RUN_ID", ""), os.environ.get("GITHUB_RUN_ATTEMPT", "")
    require(re.fullmatch(r"[1-9][0-9]*", run) and re.fullmatch(r"[1-9][0-9]*", attempt),
            "RECOVERY_CLEANUP_RUN_INVALID")
    return Path("/tmp") / ("g1-metrics-" + run + "-" + attempt)


def atomic(path, data):
    tmp = path.with_name(path.name + ".new")
    with tmp.open("x", encoding="utf-8") as stream:
        json.dump(data, stream, allow_nan=False)
        stream.flush()
        os.fsync(stream.fileno())
    os.replace(tmp, path)


def create_plan(control):
    require(control == control_path(), "RECOVERY_CLEANUP_PATH_INVALID")
    control.mkdir(mode=0o700)
    root = "/tmp/g1-target." + secrets.token_hex(4)
    account = "g1pg" + secrets.token_hex(6)
    require(not os.path.lexists(root), "RECOVERY_CLEANUP_ROOT_EXISTS")
    try:
        pwd.getpwnam(account)
    except KeyError:
        pass
    else:
        raise CleanupError("RECOVERY_CLEANUP_ACCOUNT_EXISTS")
    atomic(control / "plan.json", {"root": root, "account": account})
    Path(root).mkdir(mode=0o700)
    return Path(root), account


def private_control(control):
    require(control == control_path() and control.is_dir() and not control.is_symlink()
            and control.stat().st_uid == os.getuid()
            and stat.S_IMODE(control.stat().st_mode) == 0o700,
            "RECOVERY_CLEANUP_CONTROL_INVALID")


def plan(control):
    private_control(control)
    data = json.loads((control / "plan.json").read_text())
    require(type(data) is dict and set(data) == {"root", "account"}
            and ROOT_RE.fullmatch(data["root"]) and ACCOUNT_RE.fullmatch(data["account"]),
            "RECOVERY_CLEANUP_PLAN_INVALID")
    return Path(data["root"]), data["account"]


def command(args, accepted=(0,)):
    result = subprocess.run(["sudo", "-n", *args], env=ENV,
                            stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                            text=True, timeout=15)
    require(result.returncode in accepted, "RECOVERY_CLEANUP_COMMAND_FAILED")
    return result


def process_info(pid):
    try:
        raw = Path("/proc", str(pid), "stat").read_text()
    except (FileNotFoundError, ProcessLookupError):
        return None
    fields = raw.rsplit(")", 1)[1].split()
    return {"state": fields[0], "group": int(fields[2]),
            "session": int(fields[3]), "start": int(fields[19])}


def group_live(pgid):
    live = []
    for entry in Path("/proc").iterdir():
        if entry.name.isdecimal():
            try:
                info = process_info(int(entry.name))
            except (PermissionError, FileNotFoundError, ProcessLookupError):
                continue
            if info and info["group"] == pgid and info["session"] == pgid and info["state"] not in ("Z", "X"):
                live.append(int(entry.name))
    return live


def register_worker(control, pid):
    info = process_info(pid)
    require(info is not None and info["group"] == pid and info["session"] == pid,
            "RECOVERY_CLEANUP_WORKER_IDENTITY_INVALID")
    atomic(control / "worker.json", {"pid": pid, "start": info["start"]})


def stop_journal_worker(control):
    marker = control / "worker.json"
    if not marker.exists():
        # Child cannot pass its startup handshake before this record exists.
        return
    info = json.loads(marker.read_text())
    require(type(info) is dict and set(info) == {"pid", "start"}
            and type(info["pid"]) is int and info["pid"] > 1
            and type(info["start"]) is int and info["start"] > 0,
            "RECOVERY_CLEANUP_WORKER_RECORD_INVALID")
    pid = info["pid"]
    current = process_info(pid)
    if current is not None:
        require(current["start"] == info["start"] and current["session"] == pid
                and current["group"] == pid, "RECOVERY_CLEANUP_WORKER_IDENTITY_CHANGED")
    if not group_live(pid):
        return
    # Privileged children of the known session may outlive its runner UID
    # leader. Escalate only against the recorded, validated process group.
    for sig in ("TERM", "KILL"):
        command(["kill", "-" + sig, "--", "-" + str(pid)], accepted=(0, 1))
        end = time.monotonic() + 3
        while group_live(pid) and time.monotonic() < end:
            time.sleep(0.05)
        if not group_live(pid):
            return
    raise CleanupError("RECOVERY_CLEANUP_WORKER_GROUP_REMAINS")


def target_processes(uid):
    result = command(["pgrep", "-u", str(uid)], accepted=(0, 1))
    if result.returncode == 1:
        require(not result.stdout.strip(), "RECOVERY_CLEANUP_PROCESS_SCAN_INVALID")
        return []
    require(result.stdout.strip(), "RECOVERY_CLEANUP_PROCESS_SCAN_INVALID")
    pids = []
    for line in result.stdout.splitlines():
        require(line.isdecimal(), "RECOVERY_CLEANUP_PROCESS_SCAN_INVALID")
        info = process_info(int(line))
        if info and info["state"] not in ("Z", "X"):
            pids.append(int(line))
    return pids


def firewall_rules(uid):
    """Return only exact rule specifications from the dedicated account."""
    for executable in ("iptables", "ip6tables"):
        lines = command([executable, "-w", "5", "-S", "OUTPUT"]).stdout.splitlines()
        allowed = {
            ("-m", "owner", "--uid-owner", str(uid), "-j", "REJECT",
             "--reject-with", "icmp-port-unreachable" if executable == "iptables" else "icmp6-port-unreachable"),
        }
        if executable == "iptables":
            allowed.add(("-m", "owner", "--uid-owner", str(uid), "-m", "conntrack",
                         "--ctstate", "ESTABLISHED", "-j", "ACCEPT"))
        for line in lines:
            parts = line.split()
            if "--uid-owner" not in parts:
                continue
            index = parts.index("--uid-owner")
            if len(parts) <= index + 1 or parts[index+1] != str(uid):
                continue
            require(parts[:2] == ["-A", "OUTPUT"] and tuple(parts[2:]) in allowed,
                    "RECOVERY_CLEANUP_UNEXPECTED_UID_FIREWALL_RULE")
            yield executable, parts[2:]


def verify_mount(root):
    if not os.path.ismount(root):
        return False
    result = subprocess.run(["findmnt", "-n", "-o", "FSTYPE,OPTIONS", "--mountpoint", str(root)],
                            env=ENV, capture_output=True, text=True, timeout=5)
    fields = result.stdout.strip().split()
    require(result.returncode == 0 and len(fields) == 2 and fields[0] == "tmpfs"
            and {"noswap", "nodev", "nosuid", "noexec"} <= set(fields[1].split(",")),
            "RECOVERY_CLEANUP_MOUNT_IDENTITY_INVALID")
    return True


def cleanup(control, emergency=False):
    root, account = plan(control)
    try:
        pw = pwd.getpwnam(account)
    except KeyError:
        pw = None
    uid_file = control / "uid"
    uid = None
    if pw is not None:
        uid = pw.pw_uid
        require(uid not in (0, os.getuid()) and pw.pw_dir == str(root / "target")
                and pw.pw_shell == "/usr/sbin/nologin", "RECOVERY_CLEANUP_ACCOUNT_IDENTITY_INVALID")
        if uid_file.exists():
            require(uid_file.read_text().strip() == str(uid), "RECOVERY_CLEANUP_UID_CHANGED")
        else:
            atomic(uid_file, uid)
        if emergency and target_processes(uid):
            command(["pkill", "-KILL", "-u", str(uid)], accepted=(0, 1))
            end = time.monotonic() + 8
            while target_processes(uid) and time.monotonic() < end:
                time.sleep(0.1)
        require(not target_processes(uid), "RECOVERY_CLEANUP_TARGET_PROCESSES_REMAIN")
    elif uid_file.exists():
        raw = uid_file.read_text().strip()
        require(raw.isdecimal() and int(raw) not in (0, os.getuid()),
                "RECOVERY_CLEANUP_UID_INVALID")
        uid = int(raw)
        # Do not delete rules or kill processes for an already reused UID.
        try:
            pwd.getpwuid(uid)
        except KeyError:
            pass
        else:
            raise CleanupError("RECOVERY_CLEANUP_UID_REUSED")
        require(not target_processes(uid), "RECOVERY_CLEANUP_TARGET_PROCESSES_REMAIN")

    if os.path.lexists(root):
        require(root.is_dir() and not root.is_symlink() and root.stat().st_uid == os.getuid(),
                "RECOVERY_CLEANUP_ROOT_IDENTITY_INVALID")
        if verify_mount(root):
            # Only remove files inside the validated tmpfs; never traverse
            # the underlying filesystem if the mount disappears.
            command(["find", str(root), "-mindepth", "1", "-maxdepth", "1",
                     "-exec", "rm", "-rf", "--one-file-system", "--", "{}", "+"])
            require(not command(["find", str(root), "-mindepth", "1", "-print", "-quit"]).stdout.strip(),
                    "RECOVERY_CLEANUP_STORAGE_RESIDUE")
            (control / "unmounting").touch(exist_ok=True)
            command(["umount", str(root)])
        require(not os.path.ismount(root), "RECOVERY_CLEANUP_MOUNT_REMAINS")
        root.rmdir()  # never recursively delete unmounted host directories
    if uid is not None:
        require(not target_processes(uid), "RECOVERY_CLEANUP_TARGET_PROCESSES_REMAIN")
        for executable, rule in list(firewall_rules(uid)):
            command([executable, "-w", "5", "-D", "OUTPUT", *rule])
        require(not list(firewall_rules(uid)), "RECOVERY_CLEANUP_FIREWALL_REMAINS")
    if pw is not None:
        command(["userdel", account])
        try:
            pwd.getpwnam(account)
        except KeyError:
            pass
        else:
            raise CleanupError("RECOVERY_CLEANUP_ACCOUNT_REMAINS")
    require(not os.path.lexists(root), "RECOVERY_CLEANUP_ROOT_REMAINS")
    (control / "cleanup-verified").touch(exist_ok=True)


def remove_control(control):
    # Contains no rows or credentials. Keep journal if cleanup is unverified.
    require((control / "cleanup-verified").is_file(), "RECOVERY_CLEANUP_NOT_VERIFIED")
    for entry in control.iterdir():
        require(entry.is_file() and not entry.is_symlink(), "RECOVERY_CLEANUP_CONTROL_RESIDUE")
        entry.unlink()
    control.rmdir()


def rescue():
    control = control_path()
    if not os.path.lexists(control):
        print("RECOVERY_RESCUE_NO_PENDING_JOURNAL")
        return
    private_control(control)
    stop_journal_worker(control)
    cleanup(control, emergency=True)
    remove_control(control)
    print("RECOVERY_RESCUE_RESOURCES_REMOVED_NOT_G1_CERTIFIED")


if __name__ == "__main__":
    try:
        if sys.argv[1:] == ["--rescue"]:
            rescue()
        elif len(sys.argv) == 3 and sys.argv[1] == "--normal":
            cleanup(Path(sys.argv[2]))
        else:
            raise CleanupError("RECOVERY_CLEANUP_ARGUMENTS_INVALID")
    except CleanupError as exc:
        raise SystemExit(str(exc)) from None
    except Exception:
        raise SystemExit("RECOVERY_CLEANUP_FAILED_CLOSED") from None

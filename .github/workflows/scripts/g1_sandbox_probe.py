#!/usr/bin/env python3
"""Live server-side confinement probe with public, synthetic sentinels.

No production credential or real application row is used. The SQL program
executes as a child of the actual postmaster, not just a separately confined
test process. Baseline tests first prove the fixture is accessible by DAC.
"""
import os
import re
import shlex
import socket
import subprocess
import sys
import tempfile
from pathlib import Path

PROBE = """
import errno, pathlib, socket, sys
root=pathlib.Path(sys.argv[1])
mode=sys.argv[2]
def read():
    assert (root/'read').read_text()=='fixture'
def write():
    (root/'write').write_text('fixture')
def unix():
    with socket.socket(socket.AF_UNIX,socket.SOCK_STREAM) as s:
        s.settimeout(2)
        s.connect(str(root/'listener'))
for action in (read,write,unix):
    if mode=='baseline':
        action()
    else:
        try:
            action()
        except OSError as e:
            assert e.errno in (errno.EACCES,errno.EPERM)
        else:
            raise SystemExit(7)
if mode=='sandbox':
    with socket.socket(socket.AF_INET,socket.SOCK_STREAM) as s:
        s.settimeout(2)
        try:
            s.connect(('127.0.0.1',55439))
        except OSError:
            pass
        else:
            raise SystemExit(8)
print('1')
"""


def main():
    if len(sys.argv)!=3:
        raise SystemExit(1)
    root=Path(sys.argv[1])
    account=sys.argv[2]
    if not re.fullmatch(r"/tmp/g1-target\.[a-f0-9]{8}",str(root)) or not re.fullmatch(r"g1pg[a-f0-9]{12}",account):
        raise SystemExit(1)
    clean={"PATH":"/usr/bin:/bin","LC_ALL":"C"}
    with tempfile.TemporaryDirectory(prefix="g1-probe-",dir="/tmp") as d:
        p=Path(d)
        p.chmod(0o777)
        (p/"read").write_text("fixture")
        (p/"read").chmod(0o644)
        with socket.socket(socket.AF_UNIX,socket.SOCK_STREAM) as listener:
            listener.bind(str(p/"listener"))
            (p/"listener").chmod(0o777)
            listener.listen(4)
            base=["/usr/bin/python3","-c",PROBE,d,"baseline"]
            result=subprocess.run(["sudo","-n","-u",account,"env","-i","PATH=/usr/bin:/bin",*base],
                                  env=clean,capture_output=True,text=True,timeout=10)
            if result.returncode or result.stdout.strip()!="1":
                raise SystemExit(1)
            (p/"write").unlink()
            cmd=shlex.join(["/usr/bin/python3","-c",PROBE,d,"sandbox"])
            sql=("CREATE TEMP TABLE g1_probe(v int); COPY g1_probe FROM PROGRAM "
                 + "'" + cmd.replace("'","''") + "'; SELECT v FROM g1_probe;")
            env=dict(clean,PGHOST="127.0.0.1",PGPORT="55439",PGDATABASE="postgres",
                     PGUSER="g1_restore_admin",PGPASSFILE=str(root/"pgpass"),
                     PGSSLMODE="disable",PGCONNECT_TIMEOUT="5")
            res=subprocess.run(["/usr/lib/postgresql/17/bin/psql","-X","-qAtw",
                                "-v","ON_ERROR_STOP=1","-c",sql],
                               env=env,capture_output=True,text=True,timeout=20)
            if res.returncode or res.stdout.strip()!="1" or (p/"write").exists():
                raise SystemExit(1)
    print("RECOVERY_LIVE_BACKEND_HOST_FILE_AND_UNIX_SOCKET_DENIAL=PASS")


if __name__=="__main__":
    try:
        main()
    except (Exception,SystemExit):
        raise SystemExit("RECOVERY_LIVE_SANDBOX_PROBE_FAILED_CLOSED") from None

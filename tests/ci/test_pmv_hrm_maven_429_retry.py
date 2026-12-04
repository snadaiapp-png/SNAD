"""Behavioral tests for bounded HRM Maven Central HTTP 429 recovery."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
WRAPPER = ROOT / "scripts/ci/run-pmv-hrm-maven-429-retry.sh"


class HrmMavenRetryTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(prefix="pmv-hrm-maven-")
        self.addCleanup(self.tmp.cleanup)
        self.base = Path(self.tmp.name)
        self.bin = self.base / "bin"
        self.bin.mkdir()
        self.maven_calls = self.base / "calls.txt"
        script = self.bin / "mvn"
        script.write_text(
            '#!/usr/bin/env python3\n'
            'import os, pathlib, sys\n'
            'path=pathlib.Path(os.environ["FAKE_MAVEN_CALLS"])\n'
            'index=len(path.read_text().splitlines()) if path.exists() else 0\n'
            'with path.open("a") as f: f.write("call\\n")\n'
            'modes=os.environ["FAKE_MAVEN_MODES"].split(",")\n'
            'mode=modes[index] if index < len(modes) else modes[-1]\n'
            'if mode=="ok": print("BUILD SUCCESS"); sys.exit(0)\n'
            'if mode=="429": print("Could not transfer: status code: 429, reason phrase: Too Many Requests (429)"); sys.exit(1)\n'
            'if mode=="migration429": print("Migrating schema public"); print("status code: 429"); sys.exit(1)\n'
            'print("BUILD FAILURE: compiler error"); sys.exit(13)\n'
        )
        script.chmod(0o755)
        sleep = self.bin / "sleep"
        sleep.write_text('#!/bin/sh\nexit 0\n')
        sleep.chmod(0o755)

    def run_case(self, modes, goal="test"):
        env = dict(os.environ, PATH=str(self.bin) + os.pathsep + os.environ["PATH"],
                   RUNNER_TEMP=str(self.base), FAKE_MAVEN_CALLS=str(self.maven_calls),
                   FAKE_MAVEN_MODES=modes, GITHUB_SHA="fake-sha")
        return subprocess.run(["bash", str(WRAPPER), "--batch-mode", goal],
                              capture_output=True, text=True, env=env, timeout=20)

    def calls(self):
        return len(self.maven_calls.read_text().splitlines())

    def test_retry_only_429_then_pass(self):
        result = self.run_case("429,ok")
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(self.calls(), 2)

    def test_non429_stops_without_retry(self):
        result = self.run_case("compiler")
        self.assertEqual(result.returncode, 13)
        self.assertEqual(self.calls(), 1)

    def test_persistent_429_fails_closed(self):
        result = self.run_case("429,429,429")
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(self.calls(), 3)
        self.assertIn("persisted after 3 attempts", result.stdout)

    def test_flyway_execution_start_blocks_retry(self):
        result = self.run_case("migration429", goal="flyway:migrate")
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(self.calls(), 1)
        self.assertIn("no automatic replay", result.stdout)


if __name__ == "__main__":
    unittest.main()

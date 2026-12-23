#!/usr/bin/env python3
"""Run the bounded regression plan and persist an auditable machine-readable report."""
from __future__ import annotations
import datetime as dt
import hashlib
import json
import os
import signal
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
TIMEOUT = int(os.environ.get("AVNTSD_TEST_TIMEOUT_SECONDS", "120"))
PLAN = [
    ("repository-manifests", ["scripts/validate-manifests.py"]),
    ("documentation-governance", ["scripts/validate-documentation.py"]),
    ("source-comment-integrity", ["scripts/validate-source-comments.py"]),
    ("json-artifact-integrity", ["scripts/validate-json-artifacts.py"]),
    ("build-java-core", ["scripts/build.sh"]),
    ("architecture-layering", ["scripts/test-architecture.sh"]),
    ("extension-points", ["scripts/test-extension-points.sh"]),
    ("frontend-abi-normalization", ["scripts/test-frontend-abi.sh"]),
    ("project-json-catalog", ["scripts/smoke-project-catalog.sh"]),
    ("unified-project-pipeline", ["scripts/smoke-project-pipeline.sh"]),
    ("cross-tu-identity-gates", ["scripts/smoke-cross-tu-identity.sh"]),
    ("compilation-database", ["scripts/smoke-compilation-database.sh"]),
    ("gn-ninja-build-database-export", ["scripts/smoke-build-database-export.sh"]),
    ("project-call-graph", ["scripts/smoke-project-call-graph.sh"]),
    ("project-summaries", ["scripts/smoke-project-summaries.sh"]),
    ("cross-tu-memory-ssa", ["scripts/smoke-cross-tu-memory-ssa.sh"]),
    ("git-partial-scan", ["scripts/smoke-git-partial-scan.sh"]),
    ("git-clone-failure-and-credential-redaction", ["scripts/smoke-git-clone-failure.sh"]),
    ("language-semantics-registry", ["scripts/validate-language-semantics.py"]),
    ("security-task-registry", ["scripts/validate-security-tasks.py"]),
    ("v8-review-profile-contract", ["scripts/validate-v8-profile.py"]),
    ("symbol-keyed-summaries", ["scripts/smoke-symbol-keyed-summaries.sh"]),
    ("local-control-room", ["scripts/smoke-local-control-room.sh"]),
    ("c-frontend", ["scripts/smoke-c-frontend.sh"]),
    ("source-feature-gates", ["scripts/smoke-source-feature-gate.sh"]),
    ("frontend-resource-limits", ["scripts/smoke-frontend-resource-limits.sh"]),
    ("abstract-heap-domain", ["scripts/smoke-heap-domain.sh"]),
    ("abstract-memory-integration", ["scripts/smoke-abstract-memory-analysis.sh"]),
    ("interprocedural-memory", ["scripts/smoke-interprocedural-memory.sh"]),
    ("interprocedural-memory-transfer", ["scripts/smoke-interprocedural-memory-transfer.sh"]),
    ("real-world-corpus-metadata", ["scripts/validate-real-world-corpus.py"]),
    ("cpp-integral-conversions", ["scripts/smoke-cpp-integral-conversions.sh"]),
    ("loop-invariant-inference", ["scripts/smoke-loop-inference.sh"]),
    ("loop-invariant-proofs", ["scripts/smoke-loop-proofs.sh"]),
    ("symbolic-heap", ["scripts/smoke-symbolic-heap.sh"]),
    ("solver-unknown-timeout-output-limits", ["scripts/smoke-solver-fail-closed.sh"]),
    ("cpp-memory-pipeline", ["scripts/smoke-cpp-memory.sh"]),
    ("concurrency-model", ["scripts/smoke-concurrency-model.sh"]),
    ("control-effects", ["scripts/smoke-control-effects.sh"]),
    ("legacy-compatibility", ["scripts/smoke-legacy.sh"]),
    ("loop-frontend", ["scripts/smoke-loop-frontend.sh"]),
    ("product-cli-and-sarif", ["scripts/smoke-product-cli.sh"]),
    ("native-hashing", ["scripts/smoke-native-hashing.sh"]),
    ("security-hardening", ["scripts/smoke-security-hardening.sh"]),
    ("semantic-core-integration", ["scripts/smoke-semantic-core.sh"]),
    ("external-engine", ["scripts/smoke-external-engine.sh"]),
    ("benchmark-regression", ["scripts/benchmark.sh"]),
    ("util-contracts", ["scripts/test-util-contracts.sh"]),
    ("analysis-domain-contracts", ["scripts/test-analysis-domain-contracts.sh"]),
]


def version(command: list[str]) -> str | None:
    try:
        result = subprocess.run(command, cwd=ROOT, text=True, stdout=subprocess.PIPE,
                                stderr=subprocess.STDOUT, timeout=8, check=False)
        return result.stdout.strip().splitlines()[0] if result.stdout.strip() else None
    except Exception:
        return None


def run(name: str, command: list[str], log_path: Path, env: dict[str, str]) -> dict:
    started = dt.datetime.now(dt.timezone.utc).isoformat()
    before = time.monotonic()
    status, return_code = "FAIL", None
    # Run scripts through their interpreter so a file system without the executable bit still works.
    if command and command[0].endswith(".py"):
        command = [sys.executable] + command
    elif command and command[0].endswith(".sh"):
        command = ["sh"] + command
    with log_path.open("w", encoding="utf-8") as log:
        process = subprocess.Popen(command, cwd=ROOT, env=env, stdout=log,
                                   stderr=subprocess.STDOUT, text=True, start_new_session=True)
        try:
            return_code = process.wait(timeout=TIMEOUT)
            status = "PASS" if return_code == 0 else "FAIL"
        except subprocess.TimeoutExpired:
            status = "TIMEOUT"
            try:
                os.killpg(process.pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
            process.wait()
    elapsed = round(time.monotonic() - before, 3)
    return {"id": name, "command": command, "status": status, "return_code": return_code,
            "started_at": started, "duration_seconds": elapsed,
            "timeout_seconds": TIMEOUT, "log": str(log_path.relative_to(ROOT))}


def source_fingerprint() -> str:
    digest = hashlib.sha256()
    for path in sorted(p for p in ROOT.rglob("*") if p.is_file()
                       and not any(part in {".git", "build", "target"} for part in p.relative_to(ROOT).parts)):
        digest.update(path.relative_to(ROOT).as_posix().encode("utf-8"))
        digest.update(b"\0")
        digest.update(path.read_bytes())
        digest.update(b"\0")
    return digest.hexdigest()


def main() -> int:
    stamp = dt.datetime.now(dt.timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    out = ROOT / "build" / "validation" / f"run-{stamp}"
    out.mkdir(parents=True, exist_ok=True)
    env = os.environ.copy()
    env["AVNTSD_SKIP_BUILD"] = "1"
    started_at = dt.datetime.now(dt.timezone.utc).isoformat()
    results = [{"id": name, "command": command, "status": "NOT_RUN", "return_code": None,
                "started_at": None, "duration_seconds": None, "timeout_seconds": TIMEOUT,
                "log": str((out / f"{index + 1:02d}-{name}.log").relative_to(ROOT))}
               for index, (name, command) in enumerate(PLAN)]
    summary = {status: 0 for status in ("PASS", "FAIL", "TIMEOUT", "NOT_RUN")}
    report = {
        "schema": "avntsd-regression-report/1", "started_at": started_at,
        "completed_at": None, "product_version": "3.2.3",
        "source_tree_sha256": None, "timeout_seconds_per_test": TIMEOUT,
        "environment": {"python": sys.version.split()[0], "java": version(["java", "-version"]),
                        "clang": version([os.environ.get("CLANG", "clang"), "--version"]),
                        "z3": version([os.environ.get("Z3", "z3"), "--version"])},
        "summary": summary, "tests": results,
    }
    report_path = out / "report.json"
    latest = ROOT / "build" / "validation" / "latest.json"

    def persist() -> None:
        report["summary"] = {status: sum(1 for item in results if item["status"] == status)
                             for status in ("PASS", "FAIL", "TIMEOUT", "NOT_RUN")}
        report_path.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
        latest.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")

    persist()  # A partially interrupted run still leaves an honest NOT_RUN ledger.
    for index, (name, command) in enumerate(PLAN):
        result = run(name, command, out / f"{index + 1:02d}-{name}.log", env)
        results[index] = result
        print(f"{result['status']:7} {name} ({result['duration_seconds']}s)", flush=True)
        persist()
        if result["status"] != "PASS":
            try:
                tail = (out / f"{index + 1:02d}-{name}.log").read_text(encoding="utf-8", errors="replace").splitlines()[-12:]
                for line in tail:
                    print(f"  {line}")
            except Exception:
                pass
    report["completed_at"] = dt.datetime.now(dt.timezone.utc).isoformat()
    report["source_tree_sha256"] = source_fingerprint()
    persist()
    print(f"REPORT: {report_path.relative_to(ROOT)}")
    print(f"SUMMARY: {report['summary']}")
    return 0 if report["summary"]["FAIL"] == 0 and report["summary"]["TIMEOUT"] == 0 and report["summary"]["NOT_RUN"] == 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())

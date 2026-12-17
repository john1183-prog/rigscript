#!/usr/bin/env python3
"""Posts the check run "Staging build" for the L0.3 release-like build: outcome, APK size, and on failure the R8 or
compiler lines. Reuses the helpers of ci_report.py. Never fails the job."""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import ci_report  # noqa: E402

APK = "app/build/outputs/apk/staging/app-staging.apk"


def main():
    try:
        lines = ci_report.read_lines(sys.argv[1] if len(sys.argv) > 1 else "staging.log")
        outcome = os.environ.get("BUILD_OUTCOME", "unknown")
        sha = os.environ.get("GITHUB_SHA", "?")
        size = "%.1f MB" % (os.path.getsize(APK) / 1048576.0) if os.path.exists(APK) else "no APK produced"
        title = "staging %s | app-staging.apk %s" % (outcome.upper(), size)
        parts = ["## Staging build (R8, resource shrinking, not debuggable)", "", "- commit `%s`" % sha[:7],
                 "- build step outcome: **%s**" % outcome, "- run: " + os.environ.get("RUN_URL", ""), "- app-staging.apk: " + size,
                 "- Kotlin warnings: %d" % ci_report.warning_count(lines)]
        if outcome != "success":
            errors, wrong = ci_report.compile_errors(lines), ci_report.went_wrong(lines)
            if errors:
                parts += ["", "### Compiler errors (first 80)", "```"] + errors[:80] + ["```"]
            if wrong:
                parts += ["", "### Gradle: what went wrong", "```"] + wrong[:60] + ["```"]
            tail = [ci_report.clean(l) for l in lines[-70:]]
            parts += ["", "### Gradle output, last %d lines" % len(tail), "```"] + tail + ["```"]
        text = "\n".join(parts)[: ci_report.LIMIT]
        ci_report.post(title, "%s\n\ncommit %s" % (title, sha[:7]), text, name="Staging build")
    except Exception as err:  # never fail the job
        print("staging_report: unexpected error: %r" % (err,))


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""Run ClipForge test suites one module at a time and report real XML counts.

Tests stay in Tests/. Module Gradle files point their test source sets here, so this
runner only invokes Gradle tasks and parses build/test-results XML afterwards.
"""
import argparse
import glob
import os
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MODULES = ["core-model", "core-ui", "media", "data", "feature", "app"]


def test_task(module):
    return ":core-model:test" if module == "core-model" else f":{module}:testDebugUnitTest"


def results_dir(module):
    name = "test" if module == "core-model" else "testDebugUnitTest"
    return os.path.join(ROOT, module, "build", "test-results", name)


def parse_counts(directory):
    tests = failures = errors = skipped = 0
    files = sorted(glob.glob(os.path.join(directory, "TEST-*.xml")))
    for path in files:
        try:
            root = ET.parse(path).getroot()
        except ET.ParseError:
            continue
        tests += int(root.get("tests", 0))
        failures += int(root.get("failures", 0))
        errors += int(root.get("errors", 0))
        skipped += int(root.get("skipped", 0))
    return len(files), tests, failures, errors, skipped


def run_gradle(args, extra_gradle):
    cmd = ["sh", os.path.join(ROOT, "gradlew"), "--no-daemon"] + extra_gradle + args
    print("+", " ".join(cmd), flush=True)
    return subprocess.call(cmd, cwd=ROOT)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--modules", nargs="+", choices=MODULES, default=MODULES)
    parser.add_argument("--tests", action="append", default=[],
                        help="Gradle --tests filter; repeat for more classes")
    parser.add_argument("--iterations", type=int, default=1)
    parser.add_argument("--compile-androidtest", action="store_true",
                        help="only compile :media instrumentation tests")
    parser.add_argument("--init-script", help="optional Gradle init script")
    parser.add_argument("--aapt2", help="optional android.aapt2FromMavenOverride path")
    parser.add_argument("--gradle-arg", action="append", default=[],
                        help="extra raw Gradle argument; repeat for more")
    args = parser.parse_args()

    extra = []
    if args.init_script:
        extra += ["-I", os.path.abspath(args.init_script)]
    if args.aapt2:
        extra += [f"-Pandroid.aapt2FromMavenOverride={os.path.abspath(args.aapt2)}"]
    extra += args.gradle_arg

    if args.compile_androidtest:
        task = ":media:compileDebugAndroidTestKotlin"
        return run_gradle([task] + extra, [])

    failed = False
    for iteration in range(1, args.iterations + 1):
        for module in args.modules:
            directory = results_dir(module)
            if os.path.isdir(directory):
                shutil.rmtree(directory)
            task = test_task(module)
            cmd = [task]
            for pattern in args.tests:
                cmd += ["--tests", pattern]
            code = run_gradle(cmd + extra, [])
            files, tests, failures, errors, skipped = parse_counts(directory)
            status = "PASS" if code == 0 else f"FAIL(exit {code})"
            print(
                f"[iter {iteration}/{args.iterations}] {module}: {status} "
                f"classes={files} tests={tests} failures={failures} "
                f"errors={errors} skipped={skipped}",
                flush=True,
            )
            if code != 0:
                failed = True
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())

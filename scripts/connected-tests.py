#!/usr/bin/env python3
"""Runs the connected tests on one emulator, with throwaway servers of their own. See "Connected tests" in docs/testing.md.

Usage: scripts/connected-tests.py SERIAL [--group waiting] [--shard 2/12] [--port 7399] [--ssh-port 2299] [--only CLASS[#TEST][,...]] [--times FILE]

The debug and test APKs have to be installed. It clears the data of dev.rexile.debug before each class.
Every shard lists the tests in the APK and splits them the same way, by the times in connected-times.json, so together
they always run all of them. A test that didn't report a result fails the run, and so does one that was skipped because
a server was missing. A test that fails gets one more try, and is named as flaky if that passes.
"""
import argparse
import json
import os
import pathlib
import random
import re
import shlex
import signal
import subprocess
import sys
import tempfile
import time
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parent.parent
TIMES = ROOT / "scripts" / "connected-times.json"
APP = "dev.rexile.debug"
RUNNER = APP + ".test/androidx.test.runner.AndroidJUnitRunner"
# What clearing the app and starting the tests again costs, and a test nobody has timed yet.
CLASS_SECONDS, NEW_TEST_SECONDS = 3.5, 8.0
MISSING = re.compile(r"No Rex server|No (second )?SSH server|No made-up rex")
# These mostly wait for a slow network or a server and draw little, so that two emulators can share a CI runner.
WAITING = {"DeadConnectionTest", "LiveAgentTest", "LiveFilesTest", "LiveStreamTest",
           "NativeTerminalTest", "NetworkCostTest", "SshTest", "StorageTest"}
OK, STARTED, ERROR, FAILED, IGNORED, ASSUMED = 0, 1, -1, -2, -3, -4


def results(output):
    """(class#method, code, seconds or None, reason) of each finished test, from `am instrument -r`."""
    found, fields, key, began = [], {}, None, {}
    for stamp, line in output:
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key, _, value = line[len("INSTRUMENTATION_STATUS: "):].partition("=")
            fields[key] = value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            code = int(line.split(": ")[1])
            name = fields.get("class", "") + "#" + fields.get("test", "")
            if code == STARTED:
                began[name] = stamp
            elif code in (OK, ERROR, FAILED, IGNORED, ASSUMED):
                found.append((name, code, stamp - began[name] if name in began else None, "" if code == OK else fields.get("stack", "")))
            fields, key = {}, None
        elif key and not line.startswith("INSTRUMENTATION_"):
            fields[key] += "\n" + line
    return found


def split(tests, times, count):
    """Cuts the tests, class by class, into shards of about the same length, so that few classes start twice."""
    classes = {}
    for test in sorted(tests):
        classes.setdefault(test.split("#")[0], []).append(test)

    def fill(order, limit):
        shards, load = [[]], 0.0
        for name in order:
            load += CLASS_SECONDS
            for test in classes[name]:
                seconds = times.get(test, NEW_TEST_SECONDS)
                if shards[-1] and load + seconds > limit:
                    shards.append([])
                    load = CLASS_SECONDS
                shards[-1].append(test)
                load += seconds
        return shards

    # Where the cuts fall depends on the order of the classes. Every shard tries the same ones and keeps the best.
    best, order, dice = float("inf"), sorted(classes), random.Random(1)
    shards = []
    for _ in range(300):
        low, high = 0.0, min(best, sum(times.get(t, NEW_TEST_SECONDS) + CLASS_SECONDS for t in tests) + 1)
        if len(fill(order, high - 1)) <= count:
            while high - low > 0.5:
                middle = (low + high) / 2
                low, high = (low, middle) if len(fill(order, middle)) <= count else (middle, high)
            best, shards = high, fill(order, high)
        dice.shuffle(order)
    return shards + [[] for _ in range(count - len(shards))]


class Device:
    def __init__(self, serial):
        self.adb = ["adb", "-s", serial]

    def shell(self, command):
        return subprocess.run([*self.adb, "shell", command], capture_output=True, text=True, stdin=subprocess.DEVNULL).stdout

    def instrument(self, extras, seconds):
        command = shlex.join(["am", "instrument", "-r", "-w", *extras, RUNNER])
        process = subprocess.Popen([*self.adb, "shell", command], stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                   stdin=subprocess.DEVNULL, text=True, errors="replace", start_new_session=True)
        end = signal.signal(signal.SIGALRM, lambda *_: process.kill())
        signal.alarm(int(seconds))
        try:
            return [(time.monotonic(), line.rstrip("\r\n")) for line in process.stdout]
        finally:
            signal.alarm(0)
            signal.signal(signal.SIGALRM, end)
            process.kill()
            process.wait()


def start_servers(work, port, ssh_port):
    """The Rex server and the SSH server, and the arguments that lead the tests to them."""
    env = dict(os.environ, TMPDIR=str(work))
    log = open(work / "servers.log", "w")
    running = [subprocess.Popen([ROOT / "scripts/test-server.sh", str(port)], env=env, stdout=log, stderr=log, start_new_session=True)]
    for _ in range(150):
        try:
            urllib.request.urlopen("http://127.0.0.1:%d/llms.txt" % port, timeout=2).close()
            break
        except OSError:
            time.sleep(0.2)
    else:
        sys.exit("The Rex server didn't start:\n" + (work / "servers.log").read_text()[-2000:])
    socket = next(work.glob("*/rex.sock"))
    ssh = subprocess.Popen([ROOT / "scripts/test-ssh.sh", str(socket), str(ssh_port)], env=env, stdout=subprocess.PIPE, stderr=log, text=True, start_new_session=True)
    running.append(ssh)
    extras = shlex.split(ssh.stdout.readline())
    if not extras:
        sys.exit("The SSH server didn't start:\n" + (work / "servers.log").read_text()[-2000:])
    return running, ["-e", "rexServer", "http://10.0.2.2:%d" % port, *extras]


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("serial")
    parser.add_argument("--group", choices=["waiting", "drawing"], help="only the classes in WAITING, or only the others")
    parser.add_argument("--shard", default="1/1")
    parser.add_argument("--port", type=int, default=7399)
    parser.add_argument("--ssh-port", type=int, default=2299)
    parser.add_argument("--only", default="")
    parser.add_argument("--times", help="write how long each test took to this file")
    options = parser.parse_args()
    shard, count = map(int, options.shard.split("/"))
    if not 1 <= shard <= count:
        parser.error("--shard goes from 1/N to N/N")
    device = Device(options.serial)

    listed = results(device.instrument(["-e", "log", "true"], 120))
    tests = sorted({name for name, *_ in listed})
    if options.group:
        tests = [t for t in tests if (t.split("#")[0].split(".")[-1] in WAITING) == (options.group == "waiting")]
    if options.only:
        only = options.only.split(",")
        tests = [t for t in tests if t.split(".")[-1] in only or t.split("#")[0].split(".")[-1] in only]
    if not tests:
        sys.exit("Found no tests. Are both APKs installed?")
    times = json.loads(TIMES.read_text()) if TIMES.exists() else {}
    mine = split(tests, times, count)[shard - 1]
    classes = {}
    for test in sorted(mine):
        classes.setdefault(test.split("#")[0], []).append(test)
    print("%d of %d tests, in %d classes" % (len(mine), len(tests), len(classes)), flush=True)

    passed, skipped, failed, flaky, took = [], [], {}, [], {}
    with tempfile.TemporaryDirectory(prefix="rx", ignore_cleanup_errors=True) as folder:
        running = []
        try:
            running, extras = start_servers(pathlib.Path(folder), options.port, options.ssh_port)

            def run(names):
                device.shell("pm clear " + APP)
                limit = 60 + 3 * sum(times.get(t, 60) for t in names)
                output = device.instrument([*extras, "-e", "class", ",".join(names)], limit)
                done = {name: (code, seconds, reason) for name, code, seconds, reason in results(output)}
                tail = "\n".join(line for _, line in output[-15:])
                return {t: done.get(t, (ERROR, None, "Gave no result. The last output was:\n" + tail)) for t in names}

            for name, names in classes.items():
                began = time.monotonic()
                outcome = run(names)
                bad = [t for t in names if outcome[t][0] in (ERROR, FAILED) or MISSING.search(outcome[t][2])]
                if bad:
                    first = {t: outcome[t][2] for t in bad}
                    outcome.update(run(bad))
                    for t in bad:
                        if outcome[t][0] in (OK, ASSUMED) and not MISSING.search(outcome[t][2]):
                            flaky.append((t, first[t]))
                for t, (code, seconds, reason) in outcome.items():
                    if seconds is not None:
                        took[t] = round(seconds, 1)
                    if code == OK:
                        passed.append(t)
                    elif code in (IGNORED, ASSUMED) and not MISSING.search(reason):
                        skipped.append((t, reason.split("\n")[0]))
                    else:
                        failed[t] = reason
                print("%s %d tests %.0fs%s" % (name.split(".")[-1], len(names), time.monotonic() - began, " FAILED" if any(t in failed for t in names) else ""), flush=True)
        finally:
            for process in running:
                # test-server.sh removes its folder when its server ends, so the whole group gets the signal.
                try:
                    os.killpg(process.pid, signal.SIGTERM)
                except ProcessLookupError:
                    pass
                process.wait()

    if options.times:
        pathlib.Path(options.times).write_text(json.dumps(took, indent=0, sort_keys=True) + "\n")
    actions = os.environ.get("GITHUB_ACTIONS") == "true"
    for t, reason in skipped:
        print("skipped %s: %s" % (t, reason))
    for t, reason in flaky:
        print(("::warning title=Flaky test::" if actions else "flaky ") + t + " passed on its second try")
        print(reason[:3000])
    for t, reason in failed.items():
        print(("::error title=Connected test::" if actions else "FAILED ") + t)
        print(reason[:6000])
    print("%d passed, %d skipped, %d flaky, %d failed" % (len(passed), len(skipped), len(flaky), len(failed)))
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()

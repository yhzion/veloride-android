#!/usr/bin/env python3
"""Rehearse swap.py on a dummy service with a fake systemctl; touches no real unit.

The incumbent is this file served by the system Python. The candidate "binary" is
a copy of that interpreter, so executable and hash checks run for real.
"""

import fcntl
import hashlib
import json
import os
import shutil
import signal
import socket
import subprocess
import sys
import sysconfig
import tempfile
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

UNIT = "rehearsal.service"
# Another deployment's drop-in, carrying the same marker line as ours.
FOREIGN = (
    "# Owned by backend/deploy/swap.py. Remove with its rollback command.\n[Service]\n"
)


def serve(port, mode):
    if mode == "crash":
        sys.exit(1)

    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            body = b'{"runtime":"dummy"}'
            self.send_response(200 if mode == "healthy" else 503)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def log_message(self, *args):
            pass

    ThreadingHTTPServer(("127.0.0.1", int(port)), Handler).serve_forever()


def alive(pid):
    try:
        stat = Path(f"/proc/{pid}/stat").read_text()
    except OSError:
        return False
    return stat.rsplit(")", 1)[1].split()[0] not in ("Z", "X")


def stop(pid):
    if pid and alive(pid):
        os.kill(pid, signal.SIGTERM)
        deadline = time.monotonic() + 3
        while alive(pid):
            if time.monotonic() > deadline:
                os.kill(pid, signal.SIGKILL)
            time.sleep(0.02)


def load(root):
    """What the fake manager reads from the unit and its drop-ins."""
    unit = root / "config/systemd/user" / UNIT
    dropins = sorted(Path(str(unit) + ".d").glob("*.conf"))
    loaded = {"dropins": [str(p) for p in dropins], "exec": [], "env": {}}
    for source in [unit, *dropins]:
        for line in source.read_text().splitlines():
            key, _, value = line.partition("=")
            if key == "ExecStart":
                loaded["exec"] = value.split()
            elif key == "EnvironmentFile":
                pairs = Path(value).read_text().splitlines()
                loaded["env"] = dict(pair.split("=", 1) for pair in pairs)
    return loaded


def fake_systemctl(root, args):
    state_path = root / "manager.json"
    if state_path.exists():
        state = json.loads(state_path.read_text())
    else:
        state = {"pid": 0, **load(root)}
    command = args[1]
    if command == "daemon-reload":
        if (root / "usurp").exists():  # someone else writes while apply is staging
            (root / "usurp").unlink()
            folder = root / "config/systemd/user" / (UNIT + ".d")
            (folder / "zz-release-swap.conf").write_text(FOREIGN)
            (folder / "other.conf").write_text("[Service]\n")
        state.update(load(root))
    elif command == "restart":
        stop(state["pid"])
        state["pid"] = subprocess.Popen(
            state["exec"],
            cwd=root / "app",
            env={**os.environ, **state["env"]},
            stdin=subprocess.DEVNULL,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            start_new_session=True,
        ).pid
    elif command == "show":
        running = state["pid"] and alive(state["pid"])
        properties = {
            "LoadState": "loaded",
            "ActiveState": "active" if running else "inactive",
            "SubState": "running" if running else "dead",
            "MainPID": state["pid"] if running else 0,
            "Type": "simple",
            "Restart": "on-failure",
            "KillMode": "control-group",
            "KillSignal": 15,
            "NeedDaemonReload": "no",
            "TriggeredBy": "",
            "DropInPaths": " ".join(state["dropins"]),
            "UnitFileState": "enabled",
            "FragmentPath": str(root / "config/systemd/user" / UNIT),
        }
        print("\n".join(f"{key}={value}" for key, value in properties.items()))
    state_path.write_text(json.dumps(state))


def listener_decisions():
    """Check same-port decisions on made-up socket tables; opens no socket."""
    sys.dont_write_bytecode = True
    import swap

    def refused(function, *args):
        try:
            function(*args)
        except swap.Refused:
            return True
        return False

    def decide(rows, own, inodes):
        peers = swap.allowed_peers(rows, 9000, inodes)
        return swap.judge_listeners(rows, own, 9000, peers)

    # /proc/net forms of 127.0.0.1, ::1, 192.0.2.5 and 2001:db8::5.
    local = ("0100007F", 9000, "0A", "1")
    local6 = ("0" * 24 + "01000000", 9000, "0A", "2")
    peer = ("050200C0", 9000, "0A", "3")
    peer6 = ("B80D0120" + "0" * 16 + "05000000", 9000, "0A", "4")
    shared = [local, peer, peer6]
    both = ["3", "4"]

    assert decide([local], {"1"}, []) == {"1"}
    assert decide(shared, {"1"}, both) == {"1"}
    for rows, own, inodes in (
        (shared, {"1"}, []),
        (shared, {"1"}, ["3"]),
        (shared, {"1"}, [*both, "99"]),
        (shared, {"1", "3"}, both),
        (shared, set(), both),
        ([peer, peer6], {"1"}, both),
        ([*shared, local6], {"1"}, both),
        ([*shared, local6], {"1", "2"}, both),
        ([local6, peer], {"2"}, ["3"]),
        ([*shared, ("0100007F", 9001, "0A", "5")], {"1", "5"}, both),
        ([local, ("0" * 8, 9000, "0A", "3")], {"1"}, ["3"]),
        ([local, ("0" * 32, 9000, "0A", "4")], {"1"}, ["4"]),
        ([local, ("0000000000000000FFFF000000000000", 9000, "0A", "4")], {"1"}, ["4"]),
    ):
        assert refused(decide, rows, own, inodes), (rows, own, inodes)

    peers = swap.allowed_peers(shared, 9000, both)
    for changed in (
        [local, peer],
        [local, peer, (*peer6[:3], "40")],
        [local, peer, ("060200C0", 9000, "0A", "4")],
        [*shared, ("070200C0", 9000, "0A", "5")],
    ):
        assert refused(swap.judge_listeners, changed, {"1"}, 9000, peers), changed

    swap.tcp = lambda: [*shared, (peer[0], 9000, "01", "6")]
    assert refused(swap.check_idle, 9000, 0)
    print("ok: same-port listener decisions, including busy peer connections")


def rehearse():
    listener_decisions()
    root = Path(tempfile.mkdtemp(prefix="swap-rehearsal-")).resolve()
    try:
        python = os.path.realpath(sys.executable)
        here = Path(__file__).resolve()
        app = root / "app"
        units = root / "config/systemd/user"
        for directory in (app, units, root / "bin"):
            directory.mkdir(parents=True)
        shutil.copy(here, app / "incumbent.py")
        shutil.copy(here, app / "candidate.py")
        with socket.socket() as probe:
            probe.bind(("127.0.0.1", 0))
            port = probe.getsockname()[1]
        unit = units / UNIT
        unit.write_text(
            f"[Service]\nExecStart={python} incumbent.py serve {port} healthy\n"
        )
        original = unit.read_bytes()
        control = root / "bin/systemctl"
        control.write_text(f'#!/bin/sh\nexec {python} {here} systemctl {root} "$@"\n')
        control.chmod(0o700)
        environment = root / "private.env"
        environment.write_text(
            f"PYTHONHOME={sys.base_prefix}\n"
            f"LD_LIBRARY_PATH={sysconfig.get_config_var('LIBDIR')}\n"
        )
        environment.chmod(0o600)
        env = {
            **os.environ,
            "PATH": f"{root / 'bin'}:{os.environ['PATH']}",
            "XDG_CONFIG_HOME": str(root / "config"),
        }
        dropin = units / (UNIT + ".d") / "zz-release-swap.conf"
        state_dir = str(root / "state")
        with open(python, "rb") as file:
            sha256 = hashlib.file_digest(file, "sha256").hexdigest()

        def manager_pid():
            return json.loads((root / "manager.json").read_text())["pid"]

        def run(expected, *args):
            time.sleep(0.2)  # let earlier connections close
            result = subprocess.run(
                [python, str(here.with_name("swap.py")), *args],
                env=env, capture_output=True, text=True, timeout=60,
            )
            assert result.returncode == expected, (
                f"{args[0]}: exit {result.returncode}, wanted {expected}\n{result.stderr}"
            )
            return result

        def wait_listening():
            deadline = time.monotonic() + 5
            while True:
                try:
                    socket.create_connection(("127.0.0.1", port), 1).close()
                    return
                except OSError:
                    assert time.monotonic() < deadline, "dummy service did not start"
                    time.sleep(0.05)

        def apply(expected, mode, state=state_dir, extra=()):
            old = json.loads(run(0, "identify", "--unit", UNIT, "--port", str(port)).stdout)
            candidate = [str(app / "candidate.py"), "serve", str(port), mode]
            return run(
                expected, "apply", "--unit", UNIT, "--port", str(port),
                "--state-dir", state, "--binary", python, "--sha256", sha256, *extra,
                "--health-url", f"http://127.0.0.1:{port}/health",
                "--health-same", "runtime",
                "--old-pid", str(old["old_pid"]),
                "--old-identity", old["old_identity"],
                "--env-file", str(environment),
                *[f"--arg={item}" for item in candidate],
                "--quiet", "0.3", "--ready-timeout", "3",
            )

        def serving(script):
            command = Path(f"/proc/{manager_pid()}/cmdline").read_bytes()
            return script.encode() in command

        def rollback(expected, state=state_dir):
            return run(
                expected, "rollback", "--unit", UNIT, "--state-dir", state,
                "--quiet", "0.3",
            )

        def untouched(message, state):
            """A refused rollback restarts nothing and leaves the drop-in alone."""
            pid = manager_pid()
            content = dropin.read_bytes() if dropin.exists() else None
            stderr = rollback(1, state).stderr
            assert message in stderr, stderr
            assert manager_pid() == pid
            assert (dropin.read_bytes() if dropin.exists() else None) == content

        def manager(*args):
            subprocess.run([str(control), "--user", *args], env=env, check=True)

        manager("restart", UNIT)
        wait_listening()

        before = manager_pid()
        with socket.create_connection(("127.0.0.1", port), 1):
            assert "connections are open" in apply(1, "healthy").stderr
        assert manager_pid() == before and not dropin.exists()
        print("ok: busy service refused, not restarted")

        time.sleep(0.2)
        apply(3, "unhealthy")
        assert serving("incumbent.py") and not dropin.exists()
        print("ok: failed health rolled back")

        apply(0, "healthy")
        assert serving("candidate.py") and dropin.exists()
        assert os.readlink(f"/proc/{manager_pid()}/exe").startswith(state_dir)
        print("ok: swap verified")

        (app / "incumbent.py").unlink()
        time.sleep(0.2)
        run(0, "rollback", "--unit", UNIT, "--state-dir", state_dir, "--quiet", "0.3")
        assert serving("incumbent.py") and not dropin.exists()
        assert (app / "incumbent.py").read_bytes() == here.read_bytes()
        assert unit.read_bytes() == original
        print("ok: manual rollback, including a missing incumbent file")

        other = str(root / "other-state")
        before = manager_pid()
        assert "no record" in rollback(1, str(root / "empty-state")).stderr
        with open(units / (UNIT + ".swap-lock"), "a") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            assert "holds the lock" in apply(1, "healthy", other).stderr
        unknown = ["--peer-inode", "0"]
        run(1, "identify", "--unit", UNIT, "--port", str(port), *unknown)
        assert "--peer-inode" in apply(1, "healthy", other, unknown).stderr
        assert manager_pid() == before and not dropin.exists()
        print("ok: shared lock and unknown peer refused")

        (root / "usurp").touch()
        apply(1, "healthy", other)
        assert dropin.read_text() == FOREIGN and manager_pid() == before
        dropin.unlink()
        (dropin.parent / "other.conf").unlink()
        manager("daemon-reload")
        print("ok: refused apply left another deployment's drop-in")

        apply(3, "crash")
        assert serving("incumbent.py") and not dropin.exists()
        print("ok: failed start rolled back")

        apply(0, "healthy", other)
        untouched("replaced or changed", state_dir)
        with socket.create_connection(("127.0.0.1", port), 1):
            untouched("connections are open", other)

        ours = dropin.read_bytes()
        dropin.write_bytes(ours + b"# edited\n")
        untouched("replaced or changed", other)
        dropin.write_bytes(ours)

        extra = dropin.parent / "other.conf"
        extra.write_text("[Service]\n")
        untouched("another drop-in", other)
        extra.unlink()

        unit.write_bytes(original + b"# edited\n")
        untouched("unit file has changed", other)
        unit.write_bytes(original)

        incumbent = app / "incumbent.py"
        incumbent.chmod(0o600)
        incumbent.write_bytes(here.read_bytes() + b"# changed\n")
        untouched("incumbent file has changed", other)
        incumbent.write_bytes(here.read_bytes())

        record_path = Path(other, UNIT + ".json")
        record = json.loads(record_path.read_text())
        record_path.write_text(
            json.dumps({k: v for k, v in record.items() if k != "dropin_sha256"})
        )
        untouched("predates", other)
        record_path.write_text(json.dumps(record))
        assert serving("candidate.py")
        print("ok: stale, changed and busy rollbacks refused without a restart")

        dropin.unlink()
        rollback(0, other)
        assert serving("incumbent.py")
        stop(manager_pid())
        untouched("drop-in is gone", other)
        assert not alive(manager_pid())
        record = json.loads(record_path.read_text())
        record_path.write_text(json.dumps({**record, "phase": "restoring"}))
        rollback(0, other)
        assert serving("incumbent.py")
        print("ok: recovered our candidate and our unfinished rollback only")

        shutil.copy(here, app / "next.py")
        unit.write_bytes(original.replace(b"incumbent.py", b"next.py"))
        manager("daemon-reload")
        manager("restart", UNIT)
        wait_listening()
        untouched("unit file has changed", state_dir)
        assert serving("next.py")
        print("ok: stale record did not restart an unrelated unit")
    finally:
        if (root / "manager.json").exists():
            stop(json.loads((root / "manager.json").read_text())["pid"])
        shutil.rmtree(root, ignore_errors=True)


if __name__ == "__main__":
    if sys.argv[1:2] == ["serve"]:
        serve(*sys.argv[2:])
    elif sys.argv[1:2] == ["systemctl"]:
        fake_systemctl(Path(sys.argv[2]), sys.argv[3:])
    else:
        rehearse()

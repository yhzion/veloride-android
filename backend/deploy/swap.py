#!/usr/bin/env python3
"""Swap one local systemd --user service to an immutable binary, or roll it back.

The incumbent unit is never edited, enabled or disabled. The only change to it is
one drop-in owned by this tool, and rollback removes that drop-in.

Exit status: 0 done; 1 refused, service not restarted; 2 usage;
3 candidate failed and the incumbent is serving again; 4 rollback NOT verified.
"""

import argparse
import fcntl
import hashlib
import http.client
import json
import os
import re
import signal
import subprocess
import sys
import tempfile
import time
from pathlib import Path
from urllib.parse import urlsplit

DROPIN = "zz-release-swap.conf"
MARKER = "# Owned by backend/deploy/swap.py. Remove with its rollback command.\n"
# Nothing systemd would quote, expand or split.
SAFE = re.compile(r"[A-Za-z0-9_./:=,+@-]+")
# Server-side TCP states in which a request or response may still be in flight.
BUSY = {"01", "03", "04", "08", "09", "0B"}
PROPERTIES = (
    "LoadState,ActiveState,SubState,MainPID,Type,Restart,KillMode,KillSignal,"
    "NeedDaemonReload,TriggeredBy,DropInPaths,UnitFileState,FragmentPath"
)


class Refused(Exception):
    pass


class Interrupted(BaseException):
    pass


def say(message):
    try:
        print(message, file=sys.stderr, flush=True)
    except OSError:
        pass  # a lost terminal must not stop a rollback


def need(condition, message):
    if not condition:
        raise Refused(message)


def reason(error):
    # Only our own messages are printed; others could quote private data.
    return str(error) if isinstance(error, Refused) else type(error).__name__


def ignore_signals():
    for number in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP, signal.SIGQUIT):
        signal.signal(number, signal.SIG_IGN)


def interrupt(number, frame):
    ignore_signals()
    raise Interrupted


def digest(path):
    with open(path, "rb") as file:
        return hashlib.file_digest(file, "sha256").hexdigest()


def write(path, data, mode, exclusive=False):
    descriptor, temporary = tempfile.mkstemp(prefix=".swap-", dir=path.parent)
    try:
        with os.fdopen(descriptor, "wb") as file:
            file.write(data)
            os.fchmod(file.fileno(), mode)
            file.flush()
            os.fsync(file.fileno())
        # A hard link fails, rather than overwrites, if the path has appeared.
        (os.link if exclusive else os.replace)(temporary, path)
    finally:
        Path(temporary).unlink(missing_ok=True)
    directory = os.open(path.parent, os.O_RDONLY)
    try:
        os.fsync(directory)
    finally:
        os.close(directory)


def systemctl(*args, check=True):
    result = subprocess.run(
        ["systemctl", "--user", *args], capture_output=True, text=True, timeout=10
    )
    need(not check or result.returncode == 0, f"systemctl {args[0]} failed")
    return result.stdout


def show(unit):
    output = systemctl("show", unit, "--property=" + PROPERTIES)
    return dict(line.split("=", 1) for line in output.splitlines() if "=" in line)


def main_pid(unit):
    return int(show(unit).get("MainPID") or 0)


def check_unit(state):
    need(
        state.get("LoadState") == "loaded"
        and state.get("ActiveState") == "active"
        and state.get("SubState") == "running",
        "unit is not loaded and running",
    )
    need(state.get("Type") in ("simple", "exec"), "unit Type must be simple or exec")
    need(state.get("Restart") == "on-failure", "unit Restart must be on-failure")
    need(state.get("KillMode") in ("control-group", "mixed"), "unexpected KillMode")
    need(state.get("KillSignal") == "15", "unit KillSignal must be SIGTERM")
    need(state.get("NeedDaemonReload") == "no", "unit has changes not yet reloaded")
    need(not state.get("TriggeredBy"), "unit is socket or otherwise activated")
    need(not state.get("DropInPaths"), "unit already has a drop-in")


def started(pid):
    """Start time of a live process, or None."""
    try:
        fields = Path(f"/proc/{pid}/stat").read_text().rsplit(")", 1)[1].split()
    except OSError:
        return None
    return None if fields[0] in ("Z", "X") else fields[19]


def process(pid):
    need(pid > 0 and started(pid), "service has no live main process")
    return {
        "exe": os.readlink(f"/proc/{pid}/exe"),
        "exe_sha256": digest(f"/proc/{pid}/exe"),
        "argv": Path(f"/proc/{pid}/cmdline").read_bytes().hex(),
    }


def identity(pid):
    value = [started(pid), process(pid)]
    return hashlib.sha256(json.dumps(value, sort_keys=True).encode()).hexdigest()


def tcp():
    rows = []
    for table in (Path("/proc/net/tcp"), Path("/proc/net/tcp6")):
        if table.exists():
            for line in table.read_text().splitlines()[1:]:
                fields = line.split()
                address, port = fields[1].split(":")
                rows.append((address, int(port, 16), fields[3], fields[9]))
    return rows


def loopback(address):
    """Whether a /proc/net address (little-endian host) is loopback."""
    if len(address) == 8:
        return address.endswith("7F")
    mapped = address.startswith("0000000000000000FFFF0000") and address.endswith("7F")
    return mapped or address == "0" * 24 + "01000000"


def sockets(pid):
    found = set()
    try:
        for entry in os.scandir(f"/proc/{pid}/fd"):
            try:
                target = os.readlink(entry.path)
            except OSError:
                continue
            if target.startswith("socket:["):
                found.add(target[8:-1])
    except OSError:
        pass
    return found


def wildcard(address):
    return not address.strip("0") or address == "0000000000000000FFFF000000000000"


def outside(rows, port):
    """Address and inode of every nonloopback listener on the port."""
    return sorted(
        [row[0], row[3]]
        for row in rows
        if row[1] == port and row[2] == "0A" and not loopback(row[0])
    )


def allowed_peers(rows, port, inodes):
    """Turn --peer-inode values into the exact listeners that must stay unchanged."""
    peers = outside(rows, port)
    need(
        sorted(inode for _, inode in peers) == sorted(set(inodes)),
        "port is not loopback only, or --peer-inode does not name exactly "
        "its nonloopback listeners",
    )
    return peers


def judge_listeners(rows, own, port, peers):
    """Decide from one socket table; return the inodes the service serves."""
    listening = [row for row in rows if row[2] == "0A"]
    need(outside(listening, port) == peers, "nonloopback listeners on the port differ")
    need(not any(wildcard(address) for address, _ in peers), "a peer is a wildcard")
    need(not any(inode in own for _, inode in peers), "the service owns a peer listener")
    served = {row[3] for row in listening if row[1] == port and loopback(row[0])}
    need(served, "nothing listens on the port")
    need(served <= own, "port is served by another process")
    need(
        all(row[1] == port for row in listening if row[3] in own),
        "service has an unexpected listener",
    )
    need(
        not peers or [row[0] for row in listening if row[3] in own] == ["0100007F"],
        "with peers, the service must own exactly one listener, on 127.0.0.1",
    )
    return served


def check_listeners(pid, port, peers):
    served = judge_listeners(tcp(), sockets(pid), port, peers)
    need(
        not any(
            sockets(other) & served
            for other in os.listdir("/proc")
            if other.isdigit() and int(other) != pid
        ),
        "listening socket is shared with another process",
    )


def check_idle(port, seconds):
    deadline = time.monotonic() + seconds
    while True:
        need(
            not any(row[1] == port and row[2] in BUSY for row in tcp()),
            "connections are open on the port; active work is never cancelled",
        )
        if time.monotonic() >= deadline:
            return
        time.sleep(0.05)


def health(url, keys):
    parts = urlsplit(url)
    connection = http.client.HTTPConnection(parts.hostname, parts.port, timeout=2)
    try:
        connection.request("GET", parts.path or "/", headers={"Connection": "close"})
        response = connection.getresponse()
        body = response.read(1 << 20)
        need(response.status == 200, "health check did not return 200")
    finally:
        connection.close()
    if not keys:
        return {}
    data = json.loads(body)
    need(
        isinstance(data, dict) and all(key in data for key in keys),
        "health response lacks a --health-same field",
    )
    return {key: data[key] for key in keys}


def wait_serving(record, matches, previous_pid, deadline):
    """Wait until a new main process with the expected executable really serves."""
    failure = "no attempt"
    while time.monotonic() < deadline:
        try:
            state = show(record["unit"])
            pid = int(state.get("MainPID") or 0)
            need(
                pid != previous_pid and state.get("ActiveState") == "active",
                "service is not running a new process",
            )
            need(matches(process(pid)), "serving executable is not the expected one")
            check_listeners(pid, record["port"], record.get("peers", []))
            need(
                health(record["health_url"], record["health"]) == record["health"],
                "health fields differ from the incumbent",
            )
            need(main_pid(record["unit"]) == pid, "main process changed during checks")
            need(
                state.get("UnitFileState") == record["unit_file_state"],
                "unit enabled state changed",
            )
            return pid
        except (Refused, OSError, ValueError, http.client.HTTPException,
                subprocess.TimeoutExpired) as error:
            failure = reason(error)
        time.sleep(0.1)
    raise Refused(f"not ready in time: {failure}")


def is_incumbent(record):
    return lambda now: now == record["incumbent"]


def dropin_path(unit):
    base = os.environ.get("XDG_CONFIG_HOME") or Path.home() / ".config"
    return Path(base, "systemd/user", unit + ".d", DROPIN)


def owned(path, sha256):
    """Whether the drop-in is still byte for byte the one that was recorded."""
    return path.is_file() and not path.is_symlink() and digest(path) == sha256


def keep_files(pid, incumbent, extra, store):
    """Privately copy files the incumbent needs, in case their source goes away."""
    cwd = os.readlink(f"/proc/{pid}/cwd")
    arguments = bytes.fromhex(incumbent["argv"]).split(b"\0")[1:]
    paths = [os.path.join(cwd, os.fsdecode(item)) for item in arguments if item]
    paths = [p for p in paths if os.path.isfile(p) and os.path.getsize(p) <= 64 << 20]
    for path in extra:
        need(os.path.isfile(path), "--keep must name existing files")
        paths.append(os.path.abspath(path))
    store.mkdir(mode=0o700, exist_ok=True)
    kept = []
    for path in paths:
        data = Path(path).read_bytes()
        sha256 = hashlib.sha256(data).hexdigest()
        write(store / sha256, data, 0o400)
        mode = os.stat(path).st_mode & 0o777
        kept.append({"path": path, "copy": str(store / sha256), "mode": mode})
    return cwd, kept


def check_restorable(record):
    """Refuse, changing no file, unless a restart would only undo this record's swap."""
    systemctl("daemon-reload")
    state = show(record["unit"])
    fragment, dropin = record["fragment"], Path(record["dropin"])
    need(
        state.get("FragmentPath") == fragment
        and os.path.isfile(fragment)
        and digest(fragment) == record["fragment_sha256"],
        "unit file has changed since apply",
    )
    loaded = {os.path.realpath(p) for p in state.get("DropInPaths", "").split()}
    need(loaded <= {os.path.realpath(dropin)}, "unit has another drop-in")
    if os.path.lexists(dropin):
        need(
            owned(dropin, record["dropin_sha256"]),
            "drop-in was replaced or changed since apply",
        )
    else:
        # Recover only our still-running candidate or our own unfinished rollback.
        pid = int(state.get("MainPID") or 0)
        ours = pid and os.readlink(f"/proc/{pid}/exe") == record["release"]
        unfinished = record.get("phase") == "restoring" and (
            not pid or process(pid) == record["incumbent"]
        )
        need(ours or unfinished, "drop-in is gone; cannot show the unit is still ours")
    incumbent = record["incumbent"]
    need(
        os.path.isfile(incumbent["exe"])
        and digest(incumbent["exe"]) == incumbent["exe_sha256"],
        "incumbent executable is missing or changed",
    )
    for item in record["kept"]:
        sha256 = Path(item["copy"]).name
        need(digest(item["copy"]) == sha256, "a private incumbent copy has changed")
        need(
            not os.path.lexists(item["path"]) or digest(item["path"]) == sha256,
            "an incumbent file has changed; it is not overwritten or restarted",
        )


def mark(record, record_path, phase):
    record["phase"] = phase
    try:
        write(record_path, json.dumps(record).encode(), 0o600)
    except OSError:
        say("warning: could not update the record")  # never block a rollback


def restore(record, record_path):
    """Return to the untouched unit and verify that the incumbent serves again."""
    unit, timeout = record["unit"], record["rollback_timeout"]
    deadline = time.monotonic() + timeout
    check_restorable(record)
    mark(record, record_path, "restoring")
    dropin = Path(record["dropin"])
    if os.path.lexists(dropin):
        need(owned(dropin, record["dropin_sha256"]), "drop-in was replaced or changed")
        dropin.unlink()
    systemctl("daemon-reload")
    Path(record["cwd"]).mkdir(parents=True, exist_ok=True)
    for item in record["kept"]:
        path = Path(item["path"])
        if not path.exists():
            path.parent.mkdir(parents=True, exist_ok=True)
            write(path, Path(item["copy"]).read_bytes(), item["mode"], exclusive=True)
            say("restored a missing incumbent file from the private copy")
    pid = main_pid(unit)
    since = started(pid) if pid else None
    try:
        candidate = since and os.readlink(f"/proc/{pid}/exe") == record["release"]
    except OSError:
        candidate = False
    systemctl("reset-failed", unit, check=False)  # clear a crash loop's start limit
    systemctl("restart", "--no-block", unit)
    if candidate:
        # The candidate gets half the budget to drain before it is forced out.
        stop_by = time.monotonic() + timeout / 2
        while started(pid) == since and time.monotonic() < stop_by:
            time.sleep(0.1)
        if started(pid) == since:
            say("candidate did not stop in time; killing it")
            try:
                os.kill(pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
    wait_serving(record, is_incumbent(record), pid, deadline)
    mark(record, record_path, "restored")


def stage(args, state_dir):
    """Copy the binary and environment to content-addressed read-only files."""
    data = Path(args.binary).read_bytes()
    need(hashlib.sha256(data).hexdigest() == args.sha256, "binary does not match --sha256")
    need(data[:4] == b"\x7fELF", "binary is not an ELF executable")
    directory = state_dir / "releases" / args.sha256
    directory.mkdir(parents=True, exist_ok=True)
    binary = directory / Path(args.binary).name
    need(SAFE.fullmatch(str(binary)), "binary name has unsupported characters")
    if not binary.exists():
        write(binary, data, 0o500)
    need(digest(binary) == args.sha256, "staged release was modified")
    environment = None
    if args.env_file:
        info = os.stat(args.env_file)
        need(
            os.path.isfile(args.env_file)
            and info.st_uid == os.getuid()
            and not info.st_mode & 0o077,
            "--env-file must be your own file with no group or other access",
        )
        content = Path(args.env_file).read_bytes()
        environment = directory / ("env-" + hashlib.sha256(content).hexdigest()[:16])
        if not environment.exists():
            write(environment, content, 0o400)
        need(environment.read_bytes() == content, "staged environment was modified")
    return binary, environment


def apply(args, state_dir, record_path):
    unit, port = args.unit, args.port
    url = urlsplit(args.health_url)
    need(
        url.scheme == "http"
        and url.hostname in ("127.0.0.1", "::1")
        and url.port == port
        and not url.query,
        "--health-url must be plain HTTP on a loopback address and --port",
    )
    need(all(SAFE.fullmatch(item) for item in args.arg), "unsupported characters in --arg")
    dropin = dropin_path(unit)
    need(not os.path.lexists(dropin), "already swapped; run rollback first")
    state = show(unit)
    check_unit(state)
    pid = int(state["MainPID"])
    need(pid == args.old_pid, "main PID differs from --old-pid")
    need(identity(pid) == args.old_identity, "process differs from --old-identity")
    incumbent = process(pid)
    need(not incumbent["exe"].endswith(" (deleted)"), "incumbent executable was replaced")
    peers = allowed_peers(tcp(), port, args.peer_inode)
    check_listeners(pid, port, peers)
    check_idle(port, args.quiet)
    fragment = state.get("FragmentPath")
    need(fragment and os.path.isfile(fragment), "unit has no unit file")
    fields = health(args.health_url, args.health_same)
    binary, environment = stage(args, state_dir)
    cwd, kept = keep_files(pid, incumbent, args.keep, state_dir / "kept")
    content = MARKER + "[Service]\nExecStart=\n"
    content += "ExecStart=" + " ".join([str(binary), *args.arg]) + "\n"
    if environment:
        content += f"EnvironmentFile={environment}\n"
    content = content.encode()
    sha256 = hashlib.sha256(content).hexdigest()
    record = {
        "unit": unit,
        "port": port,
        "peers": peers,
        "fragment": fragment,
        "fragment_sha256": digest(fragment),
        "dropin_sha256": sha256,
        "health_url": args.health_url,
        "health": fields,
        "incumbent": incumbent,
        "cwd": cwd,
        "kept": kept,
        "unit_file_state": state.get("UnitFileState"),
        "dropin": str(dropin),
        "release": str(binary),
        "rollback_timeout": args.rollback_timeout,
    }
    write(record_path, json.dumps(record).encode(), 0o600)
    restarted = False
    try:
        dropin.parent.mkdir(parents=True, exist_ok=True)
        write(dropin, content, 0o600, exclusive=True)
        systemctl("daemon-reload")
        loaded = show(unit).get("DropInPaths", "").split()
        need(
            [os.path.realpath(p) for p in loaded] == [os.path.realpath(dropin)],
            "systemd did not load exactly the new drop-in",
        )
        need(main_pid(unit) == pid and identity(pid) == args.old_identity,
             "incumbent changed during staging")
        time.sleep(0.2)  # let the health probe's connection close
        check_listeners(pid, port, peers)
        check_idle(port, 0)
        restarted = True
        systemctl("restart", "--no-block", unit)
        new_pid = wait_serving(
            record,
            lambda now: now["exe"] == str(binary) and now["exe_sha256"] == args.sha256,
            pid,
            time.monotonic() + args.ready_timeout,
        )
        ignore_signals()  # verified: a late signal must not report a refusal
    except BaseException as error:
        ignore_signals()
        if not restarted:
            if owned(dropin, sha256):  # anyone else's file stays
                dropin.unlink()
            systemctl("daemon-reload")
            raise
        say(f"candidate failed ({reason(error)}); rolling back")
        try:
            restore(record, record_path)
        except Exception as failure:
            say(f"ROLLBACK NOT VERIFIED: {reason(failure)}; run rollback and check the unit")
            return 4
        say("rolled back; the incumbent is serving")
        return 3
    say(f"swapped; PID {new_pid} serves the staged binary and passed health")
    return 0


def rollback(args, record_path):
    need(record_path.exists(), "no record for this unit in --state-dir")
    record = json.loads(record_path.read_bytes())
    need(
        record.get("unit") == args.unit
        and record.get("dropin") == str(dropin_path(args.unit)),
        "record is for another unit or drop-in path",
    )
    if not os.path.lexists(record["dropin"]):
        systemctl("daemon-reload")
        try:
            wait_serving(record, is_incumbent(record), 0, time.monotonic() + 3)
            mark(record, record_path, "restored")
            say("already on the incumbent; nothing restarted")
            return 0
        except Refused:
            pass
    need("dropin_sha256" in record, "record predates ownership checks; nothing changed")
    check_idle(record["port"], args.quiet)
    own = sockets(main_pid(args.unit))
    need(
        [p for p in outside(tcp(), record["port"]) if p[1] not in own] == record["peers"],
        "peer listeners differ from those recorded at apply",
    )
    check_restorable(record)  # here a refusal is still exit 1
    ignore_signals()  # once started, finish the rollback
    try:
        restore(record, record_path)
    except Exception as error:
        say(f"ROLLBACK NOT VERIFIED: {reason(error)}; run it again and check the unit")
        return 4
    say("rolled back; the incumbent is serving")
    return 0


def arguments():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    identify = commands.add_parser("identify", help="print the incumbent's identity")
    swap = commands.add_parser("apply", help="swap to a new binary")
    back = commands.add_parser("rollback", help="remove the drop-in and verify")
    for command in (identify, swap, back):
        command.add_argument("--unit", required=True)
    identify.add_argument("--port", type=int, required=True)
    for command in (identify, swap):
        command.add_argument(
            "--peer-inode", action="append", default=[], metavar="INODE",
            help="allow this existing nonloopback listener on --port; repeat for each",
        )
    for command in (swap, back):
        command.add_argument("--state-dir", required=True)
        command.add_argument("--quiet", type=float, default=2, help="idle seconds required")
    swap.add_argument("--port", type=int, required=True)
    swap.add_argument("--binary", required=True)
    swap.add_argument("--sha256", required=True)
    swap.add_argument("--health-url", required=True)
    swap.add_argument("--health-same", action="append", default=[], metavar="JSON_KEY")
    swap.add_argument("--old-pid", type=int, required=True)
    swap.add_argument("--old-identity", required=True)
    swap.add_argument("--env-file")
    swap.add_argument("--arg", action="append", default=[], help="use --arg=VALUE")
    swap.add_argument("--keep", action="append", default=[], metavar="FILE")
    swap.add_argument("--ready-timeout", type=float, default=10)
    swap.add_argument("--rollback-timeout", type=float, default=30)
    return parser.parse_args()


def main():
    args = arguments()
    try:
        need(os.geteuid() != 0, "run as the service's user, not root")
        need(
            re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9_.@-]*\.service", args.unit),
            "--unit must be a .service name",
        )
        if args.command == "identify":
            state = show(args.unit)
            check_unit(state)
            pid = int(state["MainPID"])
            peers = allowed_peers(tcp(), args.port, args.peer_inode)
            check_listeners(pid, args.port, peers)
            print(json.dumps({"old_pid": pid, "old_identity": identity(pid)}))
            return 0
        state_dir = Path(args.state_dir).resolve()
        need(SAFE.fullmatch(str(state_dir)), "--state-dir has unsupported characters")
        state_dir.mkdir(mode=0o700, parents=True, exist_ok=True)
        info = state_dir.stat()
        need(
            info.st_uid == os.getuid() and not info.st_mode & 0o077,
            "--state-dir must be your own directory with mode 0700",
        )
        # Beside the drop-in, so every --state-dir shares one lock per user and unit.
        lock_path = dropin_path(args.unit).parent.parent / (args.unit + ".swap-lock")
        lock_path.parent.mkdir(parents=True, exist_ok=True)
        with open(lock_path, "a") as lock:
            try:
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except BlockingIOError:
                raise Refused("another run holds the lock") from None
            for number in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP, signal.SIGQUIT):
                signal.signal(number, interrupt)
            record_path = state_dir / (args.unit + ".json")
            if args.command == "apply":
                return apply(args, state_dir, record_path)
            return rollback(args, record_path)
    except (Exception, Interrupted) as error:
        say(f"refused: {reason(error)}")
        return 1


if __name__ == "__main__":
    sys.exit(main())

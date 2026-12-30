#!/usr/bin/env python3
"""Black-box contracts of the router and speech binaries. See README.md beside this file.

    python3 backend/tests/contracts.py ROUTER_BINARY SPEECH_BINARY
"""

import os
import signal
import sys
import unittest

sys.dont_write_bytecode = True  # Leaves no files in the checkout.

import harness  # noqa: E402

RUN_LIMIT = 900  # Seconds for the whole run, should a bounded wait be missed.


def interrupt(number, frame):
    raise KeyboardInterrupt(f"signal {number}")


def main():
    paths = sys.argv[1:]
    if len(paths) != 2 or not all(
        os.path.isabs(path) and os.path.isfile(path) and os.access(path, os.X_OK) for path in paths
    ):
        sys.exit("usage: contracts.py ROUTER_BINARY SPEECH_BINARY (absolute paths of executables)")
    harness.BINARIES.update(router=paths[0], speech=paths[1])

    import router_contracts
    import speech_contracts

    signal.signal(signal.SIGTERM, interrupt)
    signal.signal(signal.SIGALRM, interrupt)
    signal.alarm(RUN_LIMIT)
    loader = unittest.defaultTestLoader
    suite = unittest.TestSuite(
        loader.loadTestsFromModule(module) for module in (router_contracts, speech_contracts)
    )
    try:
        result = unittest.TextTestRunner(verbosity=2).run(suite)
    finally:
        signal.alarm(0)
        harness.kill_all()
    sys.exit(0 if result.wasSuccessful() else 1)


if __name__ == "__main__":
    main()

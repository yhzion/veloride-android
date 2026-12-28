"""Offline CI scheduling policy check (PyYAML). Read workflow data, never run its commands."""

from pathlib import Path

import yaml

# BaseLoader preserves GitHub's `on` key rather than interpreting it as a boolean.
path = Path(__file__).resolve().parents[1] / ".github/workflows/ci.yml"
workflow = yaml.load(path.read_text(), Loader=yaml.BaseLoader)
events = workflow["on"]
if (
    "pull_request" not in events
    or events["pull_request"]
    or "pull_request_target" in events
):
    raise SystemExit("Expected ordinary pull requests without branch or path filters")

# No event, actor, PR origin or rerun can select a workstation or elevate permissions.
jobs = workflow["jobs"]
for name, job in jobs.items():
    if job.get("runs-on") not in ("ubuntu-24.04", "ubuntu-latest"):
        raise SystemExit(f"{name}: expected a fixed GitHub-hosted runner")
    permissions = job.get("permissions", workflow.get("permissions"))
    if permissions != {"contents": "read"} or "environment" in job:
        raise SystemExit(f"{name}: expected read-only access without an environment")

# A skipped required job can look green. Forks and same-repo PRs must take the same path.
check = jobs["check"]
if "needs" in check or any(
    "if" in part or "continue-on-error" in part for part in [check, *check["steps"]]
):
    raise SystemExit("Required checks must run unconditionally and propagate failures")

# Veloride project rules

Standing instructions of the owner. They hold for every session that works here.

## This repository is public

- Never commit, push, attach or quote secrets: API keys, tokens, passwords, signing files, tailnet addresses, login links, or screenshots that show any of them. This includes issues, pull requests, release notes and CI logs.
- Scan what is about to be published before every push and release.
- Commit as the owner's personal address, `gplusit@gmail.com`, never a company address. It is set in this checkout's git config; check it in a new clone or worktree. Merge pull requests with `gh pr merge --author-email gplusit@gmail.com`.
- CI runs on the owner's own workstation. Code from outside collaborators must not run there without the owner's approval. The signing key stays out of the repository.

## Way of working

- Work is driven by GitHub issues: open an issue first, work on a branch, and merge into `main` through a pull request that names the issue, after CI has passed.
- Once a branch is merged into `main`, clean up: remove its worktree, the local branch and the remote branch. Check that it is merged first, and leave unmerged or uncommitted work alone.
- Versions follow semantic versioning.
- After a new version is released, update the owner's LG Velvet and Galaxy Z Fold8 directly over adb if they can be reached. A phone that can't be reached gets the version through the in-app update.

## Product

- No rules for particular apps, phones or Android versions in code or prompt. Places differ between devices, so the app tries likely ones and remembers what worked per device and version.
- Voice is the default way to ask. Text comes in only through the interface for other programs.
- Latency is the most important measure.

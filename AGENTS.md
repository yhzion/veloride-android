# Veloride project rules

Standing instructions of the owner. They hold for every session that works here.
Use English for Markdown and fixed menus. Use Korean for conversation and replies. Preserve Korean voice inputs, recognition examples and expected command values.

## This repository is public

- Never commit, push, attach or quote secrets: API keys, tokens, passwords, signing files, tailnet addresses, login links, or screenshots that show any of them. Keep device identities, addresses, private records and deployment details out of public files, issues, pull requests, release notes and CI logs.
- Scan what is about to be published before every push and release. The pre-push check is mandatory, including for tags. Use the README setup or a reviewed installation of the same checker in the shared Git hook. Verify it is executable and active for the sending checkout. Stop if missing, bypassed or failing; never use `--no-verify`. Keep the additional release scan.
- Commit as the owner's personal address, `gplusit@gmail.com`, never a company address. It is set in this checkout's git config; check it in a new clone or worktree. Merge pull requests with `gh pr merge --author-email gplusit@gmail.com`.
- CI runs only on GitHub-hosted runners. Treat its unsigned builds as untrusted. Running external code on the owner's workstation requires explicit owner approval for the exact commit; neither CI origin nor a passing check grants approval. The signing key stays out of the repository.

## Way of working

- Work is driven by GitHub issues: open an issue first, work on a branch, and merge into `main` through a pull request that names the issue, after CI has passed.
- Once a branch is merged into `main`, clean up: remove its worktree, the local branch and the remote branch. Check that it is merged first, and leave unmerged or uncommitted work alone.
- Versions follow semantic versioning. Read `versionName` and `versionCode` from the target revision's `app/build.gradle.kts`. Verify publication against the actual published release, manifest and signed APK; a changelog, tag or local build is not proof of release or installation.

## Product

- No rules for particular apps, phones or Android versions in code or prompt. Use live phone state and verify the requested result without saving or replaying action sequences.
- Voice is the default way to ask. Text comes in only through the interface for other programs.
- Open only: resolve a unique installed launcher, ask if unclear, bring its existing task forward without clearing it, confirm the package and stop. Never choose a similar icon. For an open followed by more work, the screen-action `open` establishes a repeatable starting point. Check the live screen and targets before continuing and verify the requested result. Test these paths separately.
- Correctness comes before latency. Do not skip verification to respond faster.

## Evidence

- Score the target product's rules and examples with the shared cases, not a hand-maintained copy. Record the product input hash, case hash, version, replay type and actual model with each run. Mismatched or unverified inputs are reference only. A component score, prototype app or browser trial cannot establish product acceptance.
- Review voice quality and intended meaning independently of each other and of observed actions and latency. Leave anything not observed unassessed.

## After every release

- Update **both** of the owner's designated phones directly over adb when reachable and eligible. Check each independently using the private device procedure. Verify connection, exclusive ownership, no active session or other use, and authorization for the action. Never interrupt a session. Defer only a blocked phone; leave an unreachable phone to the in-app update. Continue with the other phone.
- Check the release APK against the published digest, package, version and trusted signing certificate. Compare the installed package, version and signer before updating in place; never downgrade, uninstall to work around a mismatch or proceed on unknown evidence. Verify the installed version and signer afterwards without launching the app.
- Install permission does not grant permission to launch, tap, send input, change settings or bypass a security warning. Require separate approval for each. Keep a private result per phone, including skipped or failed actions: connection, ownership, idle status, target and observed versions, signature checks, approvals and outcomes by action, and any reason for deferral.

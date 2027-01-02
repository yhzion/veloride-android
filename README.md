# <img src="docs/icon.svg" width="40" height="40" align="absmiddle" alt=""> Veloride

Operates an Android phone by voice with a model you choose on your own [OpenCodeX](https://github.com/lidge-jun/opencodex) server, over your Tailscale network. Based on [Joyride](https://github.com/fundotinc/joyride). It needs no ChatGPT account.

The same APK works on 32-bit and 64-bit ARM phones running **Android 16 or later**. Releases published before this requirement was added keep their original minimum.

Veloride is a personal project. It is public so that its owner’s phones can update themselves; nobody promises that it works for you.

## How to use

1. Unpack the package.
2. Tap **Log in with Tailscale** and approve the phone in your browser.
3. Enter the address and an API key of your OpenCodeX server, then choose a model that can see pictures.
4. Tap **Enable app access**, then turn on [**Veloride Controls**](docs/controls.jpg) in Android’s Accessibility settings.
5. Tap **Start**, allow the microphone, and approve sharing your entire screen in Android. Say what you want done after Joy greets you. You can make more requests until you stop the session.

On Samsung Galaxy, go to **Accessibility → Installed apps → Veloride Controls** and turn on the top switch.

To launch from Quick Settings, open the **•••** menu, choose **Add to Quick Settings**, and confirm. Tap the Veloride tile to start. When it shows **Active**, tap it again to stop.

To add a home screen widget, open the **•••** menu and choose [**Add Widget to Home**](docs/widget.png). Tap Joy in the widget to start. The widget stays empty until Joy is done.

During a session Android shares the entire display with Veloride, including notifications. When working on a request, Veloride sends screen images and text to the configured server and its model provider. It leaves payment, sending, deletion, and confirmation dialogs to you.

The session ends when you tap **Stop**, stop sharing in Android, lock the screen, when another app takes the microphone, or when the session limit expires. You can still use **Mute microphone** without stopping the share.

Veloride does not capture internal playback audio. It uses Android echo cancellation to reduce speaker sound on the microphone. If Android reports active music and echo cancellation is unavailable, Veloride holds speech recognition until playback stops. Correct Joy while he works, or say “stop”.

You don’t need to wait for a result check to finish before changing your request. When Joy detects speech, further input pauses. An action already sent to Android can still finish. If the sound wasn’t a request, Joy can look at the screen again and continue.

If something isn’t where Joy looked first, he tries other places. Every request starts from the current screen, not a stored sequence of taps. Joy checks whether the requested result was achieved before finishing silently.

New versions are found when you open the app and in the background. Tap **Update to …** on Home, in the **•••** menu or the notification.

### Speech recognition

What you say goes to the computer of the server address, port 8130, and the words that were recognized go to the model like the rest of a request. Veloride doesn’t come with the service that recognizes speech there: put one in front of the speech model of your choice, for example Whisper. It answers `POST /transcribe` with `{"text": "…"}`. The request is JSON: `audio_wav_b64` holds a WAV file (16 kHz, mono, 16 bit), and `private: true` asks it to keep the words out of its log. Make it reachable from your tailnet only.

While Joy works, your speech server can also receive short previews of an utterance. With a local model and replay recording off, Joy can begin interpreting those words early. Previews aren’t saved for replay. Joy checks the full utterance before acting on it.

### Optional Clef 2 decisions

After choosing a screen model, open **••• → Clef 2 decisions**. This experiment is off by default. For a repeated adjustment, Clef can suggest checking the result before another press. It cannot choose or press a control. The screen model still verifies the whole request. An unavailable or uncertain decision falls back to the usual checks. This may take longer.

Use a separate, trusted [Decisions API](https://www.coralbricks.ai/docs/systemone) bridge on your tailnet. It must serve `POST /v1/systemone`, require its own bearer token (401 or 403 for missing or invalid credentials), and keep the CoralBricks key on the server. A chat model listing alone is not enough. If your bridge listens on loopback, expose it only to authorized tailnet clients, for example with Tailscale Serve. Do not use a public tunnel.

Enter the bridge address with an explicit port and its existing bridge token, **not** a provider key or your chat key. **Test and enable** sends synthetic examples. Once enabled, the full request text, button label and press count may go to CoralBricks via that bridge. The decision call includes no picture, audio, other screen text or history. The address and token stay saved, encrypted, until you choose **Turn off**, also through app updates and changes of the chat server or model. Clef isn’t used while no model is chosen, or while the chat server has the bridge’s address or token.

### Requests from other programs

#### Text task API v1

Open **••• → Text task** on the phone that will do the work. Choose **This phone** for a client on the same device, or **Another phone** for a client on your private network. Remote use needs a system VPN with a Tailscale IPv4 address on the receiving phone. The built-in connection to the screen model is not a system VPN. No public address or port forwarding is needed.

Give the one-time invitation privately to the client you chose. **Copy** puts it on the clipboard as sensitive data. Do not post it or save it in a log. Start screen sharing in Android before the client connects. Review the exact task in Veloride, including the account, destination and visibility. Review any clarification here too. Decline a change that asks for something else. The microphone stays off. Open Veloride to review an answer before sharing it, or to stop the session. Closing screen sharing, locking the phone or losing the selected VPN ends access. Screen sharing stops as soon as the task has ended, and you can start another one. The client can still read how the task ended, until you share the screen for the next task. A session lasts at most ten minutes and expires after 90 seconds of inactivity. Use a new invitation for a new task.

The invitation has the form `vr1:<IPv4>:<port>:<pin>:<secret>`. Connect directly to that numeric address over TLS 1.2 or later. Accept only loopback on this phone or a Tailscale IPv4 address on the chosen VPN. Never follow a redirect or use a proxy. Before sending anything, check that the SHA-256 digest of the leaf certificate's DER bytes matches `pin`. The pin, secret and session token use unpadded URL-safe Base64. They each represent 32 bytes.

Use one TLS connection per exchange. Send a four-byte big-endian byte count followed by exactly that many bytes of UTF-8 JSON (1 to 16,384 bytes). Read one response in the same format and close. Each request is a single object with integer `v: 1`, string `op`, string `key` and only the extra fields below. Do not include credentials, screen data or instructions for operating a control directly.

| `op` | `key` | Extra fields | Result |
|---|---|---|---|
| `claim` | Invitation secret | None | `{ "v": 1, "token": "…" }` once. Discard the invitation. |
| `start` | Token | `id`, `text` | Submit the goal for local review. The same ID and text return the existing state without starting again. |
| `status` | Token | `id` | Read the latest state. |
| `guide` | Token | `id`, `rev`, `text` | Pause for local review of a clarification to a running task. Use the current revision. Up to four clarifications. |
| `cancel` | Token | `id` | Stop further work. Does not undo a change already made. |

Generate `id` before starting: 16 random bytes written as 32 lowercase hex digits. `text` is a nonblank natural-language request or clarification, up to 1,600 UTF-16 code units. Line feeds are allowed, other controls are not. Status objects contain `v`, `id`, `rev` (starts at zero), `seq` (increases on changes), `steps` (observed actions) and `state`. Only `reply` includes `text`. Only `blocked` can include `reason`, and its one value is `press`: the task stopped before a button that Veloride leaves to the owner, such as a confirmation. The owner has to check the screen and press it. Do not treat a step count or a reply as proof of a completed change.

`approval`, `guidance` and `sharing` require a decision on the receiving phone about a task, clarification or outgoing answer respectively. `running` includes verification. It also lasts while the owner has opened another app: the task waits up to 2 minutes for its own app to return to the front, then ends as `blocked`. If the owner leaves just after an input was sent, the task looks at its result once the app is back and never sends the input again. When it is not certain that the input was sent, the task ends as `uncertain` or `blocked`. Terminal states are `verified` (observed completion), `reply` (a checked answer the owner agreed to share), `blocked`, `uncertain`, `cancelled` and `declined`. An error has only `v` and `error`: `invalid`, `denied`, `busy`, `stale` or `unavailable`. Repeated failed authentication ends the session. If a response is lost, query status or cancel with the original ID. Never repeat a change, switch devices or assume success on loss of contact. Check the app before starting another task.

#### Velody same-phone handoff v1

On the same phone, Velody can ask for one task without a manual invitation. Check the exact request, account, destination and privacy on the sheet. **Allow once** approves that request and returning its checked answer to Velody. Only if the sheet says so, Velody also sends the answer to your PC to read aloud. People nearby can hear it. Android still asks to share the whole display with Veloride for **every** task. Tap the ongoing notification to stop. Android can hide notifications if they are disabled; the screen-sharing control also stops the task.

Only `io.github.yhzion.velody` and `io.github.yhzion.veloride` with the pinned release certificates can pair this way. Debug builds pair only with their `.debug` counterparts signed with the same key. Both the launching app and the activity receiving the result must be Velody. Other clients use the text task API above.

Start `io.github.yhzion.veloride.action.HAND_OFF_TASK` for a result with category `DEFAULT`, `setPackage` set to the matching Veloride package, identity sharing enabled in the activity options and no `NEW_TASK`. Supply only `v` (Int `1`), `text` (String, exact v1 goal), `launch` (String, fresh 32 lowercase hex digits) and `spoken` (Boolean, whether the answer may go to the PC for speech). The question expires after 90 seconds.

`RESULT_OK` returns `launch` and `invitation` (a private loopback `vr1:` invitation). `RESULT_CANCELED` returns `launch` and `reason` (`declined`, `share`, `busy`, `setup`, `locked`, `invalid` or `expired`); an unproven caller gets no extras. Treat a missing, stale or malformed result as cancellation. Never save or log the invitation.

Use the same TLS protocol. Claim and `start` within 15 seconds of session creation, with the exact text shown, including whitespace. A different goal ends access. Nothing runs until `start`. A successful start goes straight to `running` from Home. Each `guide` needs a separate approval of the exact clarification in Velody for this task and revision; it resumes `running` with the next `rev`. A checked answer goes straight to `reply`. Sharing stops before Velody comes forward for the answer. `blocked` with `reason: press` leaves the form in front for you. These exceptions to the review steps do not apply to manual or remote sessions.

#### Local diagnostics over adb

A computer connected over adb can send text during an idle, already-approved sharing session. Start sharing from Veloride first; adb cannot approve or start sharing. The sender needs Android’s `DUMP` permission.

```sh
V="io.github.yhzion.veloride/inc.fun.joyride.skydive.RequestReceiver"
adb shell "am broadcast -n $V --es text 'Turn on the dark theme'"  # result=1, data="started"
adb shell "am broadcast -n $V"                                     # data: what became of it
adb shell "am broadcast -n $V --ez stop true"                      # stops it
```

|Result|Data|
|---|---|
|1|`started`, `working`, `done`, `stopped`, `said: …` with the words shown to you, or `idle`|
|0|Not started: app control is off, screen sharing has not started, the session is busy, or the request is empty.|

To find out why a request went wrong, read the record: the sentences that were heard and what they were taken for, and for each step the screen, the model’s answer and what came of it. It stays on the phone, at most 2 MB, never enters Android’s log, and may hold anything that was said or shown.

```sh
adb shell "am broadcast -n $V --es record read"                    # the latest 100,000 characters, one JSON object a line
adb shell "am broadcast -n $V --es record read --ei skip 100000"   # those before them
adb shell "am broadcast -n $V --es record clear"                   # deletes it
```

To see where the time went, read the log. Each sentence that became a request leaves one line, without any words of it:

```sh
adb logcat -s Ride:I | grep "pace "
# pace speech open+screen: ended 520, recognized 810, sorted 1100, routed 1390, …, acted 2020, confirmed 4300, done 4320 ms
```

The numbers are milliseconds since the last sound of the sentence, or since the request came in for `text`. `ended` is when the microphone took the sentence for finished, `acted` when the first input left for the phone, and `confirmed` when the result was checked. The kind is `open`, `media`, `screen`, or `open+screen` for opening an app and going on in it. The last word is `done`, `told` with a message, `changed` by a correction, which has a line of its own, or `stopped`.

### Recordings for replay

Off until you turn it on under **••• → Recordings for replay**. It keeps each request as it went out: what was sent to the model, the speech service and the decision bridge, with the pictures and sounds in it, their answers, and what Joy did. So a request can be sent again, to compare models or settings. It also keeps a video of the shared screen while a request is carried out, for people to look at; no model gets it. Recordings stay on the phone for 7 days, at most 2 GB, outside Android’s backup.

A request is kept only if no password field was found on the screen at any time while it was carried out and every check for one succeeded. A window that shows accessibility services nothing, such as one an app protects as a whole or draws by hand, as many games do, cannot be checked. The same goes for the requests it is linked to by what you said about them. This cannot see everything: a PIN pad or a field that its app does not mark as a password, a field in a part of a window that its app hides from accessibility services, a field that comes and goes between two checks, or a password made visible before the request. **Delete all** removes the recordings and the record of what was heard.

With Python 3 on a computer connected over adb (`ANDROID_SERIAL` picks the phone):

```sh
python3 scripts/replay.py pull recordings/                  # copies them; it changes nothing on the phone
python3 scripts/replay.py unpack recordings/NAME.zip out/   # bodies, answers, pictures, sounds and the video
python3 scripts/replay.py run recordings/*.zip              # checks every hash
VELORIDE_REPLAY_KEY=… python3 scripts/replay.py run recordings/*.zip --server my-computer:10100 --kind chat
```

With `--server` the calls are sent again, byte for byte, and status, time, tokens and finish reason are shown then and now. `--model`, `--temperature` and `--max-tokens` change only those fields, and the call is marked as overridden. `--kind` picks `chat`, `speech` (port 8130) or `decision` (your bridge, with its token as the key). Treat the copies like the phone: they hold your screens and your words.

`video.mp4` is H.264, at most 1280 pixels long, in the shape the screen had at its first frame (a turned or folded screen is fitted into it). It has a frame only when the screen changed, at most four a second, each at its real time: the frame at position *t* was on screen at `at` + *t* milliseconds, with `at` from `video.json`, on the same clock as `at` in `events.jsonl`. It starts with the first screen change seen while the request is carried out, so a request on a still screen may have none. Only the request being carried out is filmed, the newest one if two overlap. The video takes at most a quarter of the memory a request may use (16 MB at most) and five minutes, and gives way to calls, sound and events. Videos count towards the 2 GB. When space is needed for the calls, sound and events of a new recording, the oldest recordings go first, each as a whole. No recording goes to make room for a new video: one that does not fit in the space left, or cannot be written, is left out (`size`). The recording’s description says `video` with `cut` (`size`, `long` or `replaced`) for one that ended early, or with one word for why there is none: `still`, `size`, `replaced`, `encoder`, `muxer` or `memory`.

## Develop

Use JDK 21, Android SDK 37, Build Tools 37.0.0 or 36.0.0, an Android NDK and Go 1.21+. The Tailscale node in `native/tailscale` is built with the app; Go fetches the toolchain that `go.mod` names. Set `JAVA_HOME` and `ANDROID_HOME`.

For a debug build, run `./gradlew assembleDebug` and install `app/build/outputs/apk/debug/app-debug.apk`.
Look for **Veloride Dev** and **Veloride Controls (Dev)** when testing alongside the release app. It doesn’t look for updates.

```sh
./gradlew testDebugUnitTest lintRelease
./gradlew emulatorDebugAndroidTest  # The screen tests, on an Android 16 emulator that Gradle downloads, starts and removes
./gradlew connectedDebugAndroidTest  # The same on a device of yours. Set ANDROID_SERIAL first
```

## Before every push

Check everything going public, **including the first push**. With Git and Python 3, run `./scripts/test-publication.sh` (temporary local repositories only), then `./scripts/check-publication.py` for `HEAD`, or give it a branch or tag. No Android SDK or signing files are needed. `--since OLD NEW` checks just the history added by `NEW` relative to `OLD`.

Install the executable hook once, after those checks. From the repository root, inspect `git config --show-origin --get-all core.hooksPath` and `git rev-parse --git-path hooks`. Only if the setting is **unset** and the default hooks directory belongs to this checkout, link without replacing anything (GNU `ln`):

```sh
hooks=$(git rev-parse --git-path hooks) &&
  ln -sT "$PWD/.githooks/pre-push" "$hooks/pre-push"
```

Keep the linked checkout in place. Linked worktrees can share hooks. In each sending worktree, check `git rev-parse --git-path hooks/pre-push`, verify that the effective hook is executable and make sure the checker is present there. If a hooks path or `pre-push` already exists, don’t redirect or overwrite it. Have its maintainer chain `.githooks/pre-push` with the existing checks, giving **each** the complete original Git input and stopping on any failure. Don’t bypass the hook.

For worktrees that can change branches independently, a shared hook may instead run an installed, reviewed copy of `scripts/check-publication.py --pre-push` outside the checkout. Compare the installed checker with the reviewed version before use and when updating it. Do not execute an untrusted branch's copy as a shared hook.

The hook checks every outgoing ref against Git’s actual object IDs. New branches and tags get their entire reachable history; deletions send no objects. It checks raw author, committer and tagger addresses, messages, names and file contents, including changes later undone. Fetch missing history or fix a moved ref and retry if the check cannot finish.

The identity rule starts after the fixed upstream Joyride import. It still applies to all new commits and tag annotations, including later upstream changes. The content check includes inherited objects too.

**Review the exact changes yourself**, including screenshots, recordings, archives, release notes and their context. Look for personal details, identifiers and anything not meant to be public. Pattern checks on bytes can’t interpret images, unpack apps or judge context. Repeat the review if the targets change.

## Release

Bump `versionCode` and `versionName` ([semantic versioning](https://semver.org/)) in `app/build.gradle.kts`, and describe the version in `CHANGELOG.md`: phones show that text. The signing key is `release.p12` (alias `veloride`) with its one-line `password` file in `~/.local/share/veloride`; set `VELORIDE_KEY_DIR` to use another folder. Keep a copy: without this key, installed apps can’t be updated.

Run `./scripts/release.sh` to test, sign, and verify. Once the version is merged into `main`, run `./scripts/release.sh --publish` there. It repeats the publication check, checks the release files and additionally checks for the signing password **only in the signing environment**. It publishes the checked commit from a clean, pushed `main` and creates the GitHub Release that the app’s update check reads.

---

[MIT License](LICENSE). Based on Joyride by [fun.inc](https://fun.inc/). Not affiliated with OpenAI.

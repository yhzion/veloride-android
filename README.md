# <img src="docs/icon.svg" width="40" height="40" align="absmiddle" alt=""> Veloride

Operates an Android phone by voice with a model you choose on your own [OpenCodeX](https://github.com/lidge-jun/opencodex) server, over your Tailscale network. Based on [Joyride](https://github.com/fundotinc/joyride). It needs no ChatGPT account.

The same APK works on 32-bit and 64-bit ARM phones running **Android 13 or later**.

Veloride is a personal project. It is public so that its owner’s phones can update themselves; nobody promises that it works for you.

## How to use

1. Unpack the package.
2. Tap **Log in with Tailscale** and approve the phone in your browser.
3. Enter the address and an API key of your OpenCodeX server, then choose a model that can see pictures.
4. Tap **Enable app access**, then turn on [**Veloride Controls**](docs/controls.jpg) in Android’s Accessibility settings.
5. Tap **Start**, allow the microphone, and say what you want done. One request can follow another until you tap **Stop**.

On Samsung Galaxy, go to **Accessibility → Installed apps → Veloride Controls** and turn on the top switch.

To launch from Quick Settings, open the **•••** menu, choose **Add to Quick Settings**, and confirm. Tap the Veloride tile to start. When it shows **Active**, tap it again to stop.

To add a home screen widget, open the **•••** menu and choose [**Add Widget to Home**](docs/widget.png). Tap Joy in the widget to start. The widget stays empty until Joy is done.

While it works, Veloride sends pictures and texts of the screen to the server you entered, and OpenCodeX passes them to the provider of the model you chose. Listening ends when you tap **Stop**, lock the screen, when another app takes the microphone, or after three minutes without words. It doesn’t press buttons whose words say that they send, buy, delete or share something, and tells you which one is left to you.

If something isn’t where it looked first, it tries other places for up to 90 seconds. A way that worked is remembered on the phone for this device and Android version, and used again for the same request.

New versions are found when you open the app and in the background. Tap **Update to …** on Home, in the **•••** menu or the notification.

### Speech recognition

What you say goes to the computer of the server address, port 8130, and nowhere else. Veloride doesn’t come with the service that recognizes it there: put one in front of the speech model of your choice, for example Whisper. It answers `POST /transcribe` with `{"text": "…"}`. The request is JSON: `audio_wav_b64` holds a WAV file (16 kHz, mono, 16 bit), and `private: true` asks it to keep the words out of its log. Make it reachable from your tailnet only.

### Requests from other programs

A computer connected over adb can send text instead. Ordinary apps can’t: the sender needs Android’s `DUMP` permission.

```sh
V="io.github.yhzion.veloride/inc.fun.joyride.skydive.RequestReceiver"
adb shell "am broadcast -n $V --es text 'Turn on the dark theme'"  # result=1, data="started"
adb shell "am broadcast -n $V"                                     # data: what became of it
adb shell "am broadcast -n $V --ez stop true"                      # stops it
```

|Result|Data|
|---|---|
|1|`started`, `working`, `done`, `stopped`, `said: …` with the words shown to you, or `idle`|
|0|Not started: `busy`, `empty request` or `app control is off`|

## Develop

Use JDK 21, Android SDK 37, Build Tools 37.0.0 or 36.0.0, an Android NDK and Go 1.21+. The Tailscale node in `native/tailscale` is built with the app; Go fetches the toolchain that `go.mod` names. Set `JAVA_HOME` and `ANDROID_HOME`.

For a debug build, run `./gradlew assembleDebug` and install `app/build/outputs/apk/debug/app-debug.apk`.
Look for **Veloride Dev** and **Veloride Controls (Dev)** when testing alongside the release app. It doesn’t look for updates.

```sh
./gradlew testDebugUnitTest lintRelease
./gradlew connectedDebugAndroidTest  # Set ANDROID_SERIAL first
```

## Release

Bump `versionCode` and `versionName` ([semantic versioning](https://semver.org/)) in `app/build.gradle.kts`, and describe the version in `CHANGELOG.md`: phones show that text. The signing key is `release.p12` (alias `veloride`) with its one-line `password` file in `~/.local/share/veloride`; set `VELORIDE_KEY_DIR` to use another folder. Keep a copy: without this key, installed apps can’t be updated.

Run `./scripts/release.sh` to test, sign, and verify. Once the version is merged into `main`, run `./scripts/release.sh --publish` there. It refuses to publish secrets, tailnet addresses and names, files that are not committed, or commits with another address than the owner’s, and creates the GitHub Release that the app’s update check reads.

---

[MIT License](LICENSE). Based on Joyride by [fun.inc](https://fun.inc/). Not affiliated with OpenAI.

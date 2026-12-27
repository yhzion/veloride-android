# <img src="docs/icon.svg" width="40" height="40" align="absmiddle" alt=""> Veloride

A fork of [Joyride](https://github.com/fundotinc/joyride) that operates an Android phone with a model you choose on your own [OpenCodeX](https://github.com/lidge-jun/opencodex) server, over your Tailscale network. It needs no ChatGPT account.

The same APK works on 32-bit and 64-bit ARM phones running **Android 13 or later**.

[![Discord](https://img.shields.io/discord/1544483755685585028?label=Discord&logo=discord&logoColor=white&color=5865F2)](https://discord.gg/qYBbGmwBhr)

## How to use

1. Unpack the package.
2. Tap **Log in with Tailscale** and approve the phone in your browser.
3. Enter the address and an API key of your OpenCodeX server, then choose a model that can see pictures.
4. Tap **Enable app access**, then turn on [**Veloride Controls**](docs/controls.jpg) in Android’s Accessibility settings.
5. Tap **Start** and type what you want done.

On Samsung Galaxy, go to **Accessibility → Installed apps → Veloride Controls** and turn on the top switch.

To launch from Quick Settings, open the **•••** menu, choose **Add to Quick Settings**, and confirm. Tap the Veloride tile to start. When it shows **Active**, tap it again to stop.

To add a home screen widget, open the **•••** menu and choose [**Add Widget to Home**](docs/widget.png). Tap Joy in the widget to start. The widget stays empty until Joy is done.

While it works, Veloride sends pictures and texts of the screen to the server you entered, and OpenCodeX passes them to the provider of the model you chose. Open Veloride and tap **Stop** to end it at once. It doesn’t press buttons whose words say that they send, buy, delete or share something, and tells you which one is left to you.

A way that worked is remembered on the phone and used again for the same request, without asking the model.

A computer connected over adb can send a request too:

```sh
adb shell "am broadcast -n io.github.yhzion.veloride/inc.fun.joyride.skydive.RequestReceiver --es text 'Turn on the dark theme'"
```

## Develop

Use JDK 21, Android SDK 37, Build Tools 37.0.0 or 36.0.0, an Android NDK and Go 1.21+. The Tailscale node in `native/tailscale` is built with the app; Go fetches the toolchain that `go.mod` names. Set `JAVA_HOME` and `ANDROID_HOME`.

For a debug build, run `./gradlew assembleDebug` and install `app/build/outputs/apk/debug/app-debug.apk`.
Look for **Veloride Dev** and **Veloride Controls (Dev)** when testing alongside the release app.

```sh
./gradlew testDebugUnitTest lintRelease
./gradlew connectedDebugAndroidTest  # Set ANDROID_SERIAL first
```

## Release

Veloride is for personal use and isn’t published. Bump `versionCode` and `versionName` ([semantic versioning](https://semver.org/)) in `app/build.gradle.kts`, and name the version in `CHANGELOG.md`. The signing key is `release.p12` (alias `veloride`) with its one-line `password` file in `~/.local/share/veloride`; set `VELORIDE_KEY_DIR` to use another folder. Keep a copy: without this key, installed apps can’t be updated.

Run `./scripts/release.sh` to test, sign, and verify. Install `veloride.apk` from `app/build/outputs/apk/release/`.

---

[MIT License](LICENSE). Based on Joyride by [fun.inc](https://fun.inc/). Not affiliated with OpenAI.

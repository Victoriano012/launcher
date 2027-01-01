# Launcher

A one-screen Android launcher on a black background.

<img src="docs/home.png" width="240" alt="Home screen"> <img src="docs/search.png" width="240" alt="Search">

| Where | What |
|---|---|
| Top | [Living Sky](https://github.com/Victoriano012/living-sky) widget. Swipe its day strip sideways for days 6–15 |
| Bottom | The 8 apps launched most in the last 7 days |
| Right edge | The apps of the recents screen, most recent at the centre. Drag to turn, tap to reopen, swipe right to close. Needs [Shizuku](https://github.com/thedjchi/Shizuku) running; empty without it |
| Search bar | Tap it: it moves to the top and lists apps by name. Opens the app as soon as one match is left; Enter opens the first one |
| Swipe right | Pulls in the last-used of Claude, ChatGPT, Gemini (its last screen, with Shizuku) and opens it |
| In an AI app | A button in the bottom bar switches to another one; swiping left from the middle of the right edge goes home. Needs the **AI switcher** accessibility service |
| Swipe down | Opens the notifications |

## Install on the phone (Android 12+)

1. Install [Living Sky](https://github.com/raulconchello/living-sky/releases/latest) and give it location access, as its README says.
2. Install [Obtainium](https://github.com/ImranR98/Obtainium/releases/latest), tap **Add app**, paste `https://github.com/Victoriano012/launcher`, and install.
3. Press Home and choose **Launcher → Always**. Accept the widget prompt, then tap **Tap to allow usage access**.

**Updating:** every push to `main` publishes a new release. Open Obtainium and tap update.

## Build

Needs JDK 17+ and the Android SDK (build-tools, platform 36). No Gradle.

```sh
./build.sh            # build/launcher.apk
./build.sh install    # build and install on the phone attached over adb
```

Updates must be signed with the same key: `keystore/release.jks` (not in git) is also stored in the repository secrets `KEYSTORE_B64` and `KEYSTORE_PASS` for the release workflow.

<div align="center">

# Echo VR Installer

**Install and play Echo VR on your Quest, right from the headset.**

No PC, no adb, no cables. Tap install, and you're in the arena.

[**⬇ Download the latest release**](https://github.com/heisthecat31/EchoVR-Installer/releases/latest)

<img src="docs/screenshots/home.png" width="270" alt="Installer home screen" />
&nbsp;&nbsp;
<img src="docs/screenshots/installed.png" width="270" alt="Echo VR installed and ready to play" />

</div>

---

## Getting started

1. **Install this app** on your Quest. Download the APK from
   [Releases](https://github.com/heisthecat31/EchoVR-Installer/releases/latest) and sideload it (SideQuest, or any
   file manager on the headset).
2. **Open the installer and tap _Install Echo VR_ → _Install Echo VR_.** It downloads the game and its data (about
   1.8 GB on the beta channel, 1 GB on stable until it has content of its own) and sets everything up. Android asks you to confirm the install once.
3. **Tap _Permissions_** at the end and allow Echo VR its Microphone and storage permissions.
4. **Tap _Launch Echo VR_.** That's it.

You do this once. **Later updates come inside the game**, with its UPDATES popup, the same as on PC. You don't need the
installer again.

You need about 3.7 GB of free space for the install with all the content, and about 2.1 GB of it stays in use afterwards.

## Coming from an older installer

Echo VR from installer 5.0 or older is signed with another key, and Android won't install the new one over it. The app
shows **Old build** and a **Move To The New Echo VR** button: it uninstalls the old one once (you confirm), then the
install goes on by itself. The game data goes with the old build and is downloaded again.

Everything on the CDN for the channel picked in Settings (beta: `quest/dev/`, stable: `quest/prod/`) is downloaded together with the game
data: Echo Combat, the Christmas lobby, cosmetics and posters. It is put where the game keeps its own downloads, so it is there from the
first start. When a part fails or the space is short, the install goes on without it, the app says so and shows **Download Missing
Content**; otherwise the game downloads it later.

## Server configs

**Echo Configs** keeps up to four server configs and switches between them, like `/echo-config` in Discord:

- **Add:** paste a config, or pick its `config.json` file. It is checked first; a broken one is refused with the reason.
- **Use:** makes it the game's config. The one in use before is kept in the list. Close Echo VR first, then start it again.
- The configs you add here are also in the game's own **CHANGE CONFIG** list (from EVR-Runtime 0.11.2 on).

A config can hold your password. The list stays on your headset, next to the game's `config.json`; don't share it.
Uninstalling Echo VR removes the configs as well.

## What it does

- **Builds your game on your headset:** it downloads the original Echo VR app and the current
  [EVR-Runtime](https://github.com/echo-vrce/EVR-Runtime) release, puts the two together, signs the result with a key made
  on your headset, and installs it. Every file is checked first, and the EVR-Runtime release
  has to carry EVR-Runtime's own signature. If anything doesn't match, nothing is installed.
- **Goes on where it stopped:** cancelled, lost the connection, or the headset went to sleep? Tap the same button again.
- **Stable or beta:** pick the channel in **Settings**. An Echo VR that's already installed offers you the switch the next time it starts
  (from EVR-Runtime 1.0.1; before that, tap **Repair Echo VR** after changing the channel).
- **Self-updating:** tells you when a new installer version is out and installs it for you.
- **Maintenance tools:** repair Echo VR, reinstall game data, clear the download cache, or uninstall Echo VR completely.

### The key

The key is in `EchoVRInstaller/echo-vr-signing-key.pem` in the headset's storage. It never leaves the headset. Keep the file:
with it, a repair installs over your Echo VR even after you reinstall this app. Without it, Echo VR has to be uninstalled
first. Don't share it.

## Troubleshooting

| Problem | Fix |
|---|---|
| "The original Echo VR app isn't on the download server yet" | Nothing is wrong on your headset, and nothing was changed. Try again later. |
| "There is no stable release for Quest yet" | Switch to Beta in Settings, or try again later. |
| "One Uninstall First" | Your Echo VR came from an older installer, or its key is gone. Tap **Uninstall & Continue**. |
| "The connection was lost" | Tap again. The download goes on where it stopped. |
| "This Echo VR release doesn't fit the original game" | Nothing was installed. Tap **Cache**, then try again. If it stays, report it with the whole message. |
| "This Echo VR release isn't signed by EVR-Runtime" | Nothing was installed. Don't get the files elsewhere; report it. |
| Downloads don't work | Restart the headset or switch Wi-Fi networks. |
| Game crashes on launch | Grant Echo VR's permissions, tap **Repair Echo VR**, reinstall game data, then restart the headset. |

## Building from source

The installer is a plain Android Studio project (Java, minSdk 26).

```bash
./gradlew assembleDebug      # the APK ends up in app/build/outputs/apk/debug/
./gradlew testDebugUnitTest  # the tests run on the PC, no headset needed
```

The parts that don't need Android are in `app/src/main/java/com/echovr/installer/core/`: downloads, the kit
(`evr-runtime-quest.zip`), patching, aligning, the key and signing. Two options help with testing:

- `-PechovrStandInKit=<evr-runtime-quest.zip>` with the two below patches with a real kit, into `real.apk`.
- `-PechovrStandInApk=<apk> -PechovrStandInOut=<folder>` with `testDebugUnitTest` patches a full-size game and leaves the
  signed APK in that folder, for `apksigner`, `zipalign` and `aapt2`.
- `-PechovrTestHost=http://10.0.2.2:8080` with `assembleDebug` builds an app that takes everything from a stand-in server:
  `/manifest.json`, `/cdn/quest/base/...`, `/releases/latest/download/...` and `/releases/download/devtest/...`. Never publish that one.
  Its releases need a signature too: `-PechovrTestKey=<public key>` with the key that `evr-sign keygen` made (sign with `--label RELEASE`).

### Releases

GitHub builds and signs the app (`.github/workflows/build.yml`). Every push to `main` runs the tests and leaves the signed APK in the
run's artifacts. For a new version, raise `versionCode` and `versionName` in `app/build.gradle.kts` and push: a **draft** release appears.
Write what is new and press **Publish release**; from then on every installer offers it. There is no draft while EVR-Runtime's stable or
beta release has no signed kit, because this installer would refuse to install it.

It needs one repository secret, `INSTALLER_SIGNING`. `powershell -ExecutionPolicy Bypass -File tools\copy-signing-secret.ps1` puts it on
the clipboard from the key on your PC, without showing it.

---

<div align="center">

Made by **he_is_the_cat** · Fully open source · [Video guide](https://youtu.be/GQW5AAhJFDo)

</div>

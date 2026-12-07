# BtwnFlghts — Capacitor wrapper (iOS + Android)

Native-app wrapper for **BtwnFlghts** (https://btwnflghts.com), the pilot and crew
layover community. The app itself is a server-rendered Flask app; this project
packages it for the App Store and Google Play with [Capacitor](https://capacitorjs.com).

**The app loads the live site.** The Capacitor app does not bundle the web app —
`capacitor.config.json` sets `server.url` to `https://btwnflghts.com`, so the
native shell opens the live site. Ship a web change and the app picks it up;
only native changes (icon, splash, permissions, plugins) need a new store build.

- App name: **BtwnFlghts**
- App ID: **com.btwnflghts.app**
- Capacitor: 8.x

## Icon

The app icon and splash use **logo 2 — the pilot wings badge** (the concept Bobby
narrowed to). The logo pick is not final yet — to swap the icon, replace the two
source images and re-run the generator (below).

Because this repo is pushed through a text-only snapshot tool, the source
images are stored as base64 text (`assets/icon.png.b64`, `assets/splash.png.b64`)
and the generated platform icons/splashes are **not** committed — they are
regenerated on every build. Restore them locally with:

```sh
sh scripts/restore-assets.sh   # decodes the images, runs @capacitor/assets generate
npx cap sync
```

To swap the icon later, replace `assets/icon.png` / `assets/splash.png` with the
new logo, re-encode them (`base64 -w0 assets/icon.png > assets/icon.png.b64`,
same for splash), and run the script above.

## Build locally

Prereqs: Node 20+ and npm. First, restore the icon/splash images (they are
stored as base64 text — see Icon above):

```sh
npm install
sh scripts/restore-assets.sh
```

**Android** — Android Studio (or the Android SDK + JDK 17) on any OS:

```sh
npm install
npx cap sync android
cd android && ./gradlew assembleDebug   # debug APK, install on a phone to test
# Release AAB (needs a keystore — see below):
# ./gradlew bundleRelease
```

**iOS** — a Mac with Xcode:

```sh
npm install
npx cap sync ios
npx cap open ios        # opens the project in Xcode; build/run from there
```

## GitHub Actions (automatic builds)

On every push/PR to `main` (or manual run):

- **Android** (`.github/workflows/android.yml`): builds a **debug APK** and
  attaches it to the run as `btwnflghts-debug-apk`. Download it from the
  Actions run and install it on an Android phone to test. A **signed release
  AAB** is also built, but only when the keystore secrets are set in the repo
  (`ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`,
  `ANDROID_KEY_PASSWORD`); until then that job is skipped.
- **iOS** (`.github/workflows/ios.yml`): builds the app for the iOS Simulator
  on a macOS runner **without code signing** (`CODE_SIGNING_ALLOWED=NO`), to
  prove the project compiles. It does not produce a device build or an .ipa.

## What Bobby still needs for a store release

- **Google Play**: developer account created 2026-12-06 (BtwnFlghts, personal,
  under btwnflghts@gmail.com) and the upload keystore's secrets were added to
  this repo 2026-12-07, so the release AAB builds automatically on every push.
  Remaining: create the app in Play Console, upload the AAB, and run the
  14-day closed test (12+ testers) before applying for production access.
- **App Store**: an Apple Developer Program account ($99/year) and a Mac with
  Xcode. A signed release build needs certificates/provisioning from that
  account — the unsigned CI build above does not cover it. In Xcode, sign the
  `App` target with the team, archive, and upload to App Store Connect.
- **Icon**: the wings badge is the placeholder icon. When Bobby picks a final
  logo, swap `assets/icon.png` / `assets/splash.png` and regenerate (above).

## Project layout

```
capacitor.config.json   App ID, name, server.url (live site)
www/                    Minimal fallback page (the app loads the live URL)
assets/                 icon.png.b64 + splash.png.b64 sources (base64)
scripts/restore-assets.sh  Decodes the images, regenerates platform icons
android/                Native Android project (Capacitor)
ios/                    Native iOS project (Capacitor)
.github/workflows/      Android APK/AAB + iOS unsigned builds
```

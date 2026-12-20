# Continuum

**Make an Android / Google TV feel like part of the Apple ecosystem.**

Continuum turns any Android TV or Google TV into something that behaves like an Apple TV:

- **AirPlay receiver.** Your TV appears in **Screen Mirroring** on your Mac, iPhone and iPad. You can mirror your screen, or use the TV as an **extended display** for your Mac, with sound.
- **Apple TV–style home screen.** It shows a large preview of the selected app (trailers for Netflix, Prime Video, YouTube, Apple TV and Spotify), a frosted dock and a live 4K screensaver (rainy rooms, koi ponds, jellyfish, fireplaces…).
- **A remote for iPhone and Mac.** It has a touch surface like Apple's Remote app, uses your phone's volume buttons and finds your TV automatically.
- **Optional clean-up.** It can disable preinstalled apps you don't use. Every change can be undone.

> Continuum is an independent project. It is not affiliated with or endorsed by Apple or Google. AirPlay, Apple TV, iPhone, iPad and Mac are trademarks of Apple Inc.; Android TV and Google TV are trademarks of Google LLC.

## Install (one command)

On a Mac or Linux computer on the same Wi-Fi as your TV:

```sh
curl -fsSL https://raw.githubusercontent.com/melodyLeonard/continuum/main/install.sh | bash
```

The script:

1. Downloads `adb` if you don't have it.
2. Finds your TV on the network.
3. Asks you to press **Allow** on the TV.
4. Installs the Continuum TV app and sets it as the home screen.
5. Offers to disable preinstalled apps.

It saves everything it changes in `~/.continuum`, so the TV can be put back exactly as it was.

The first time, you need to turn on developer mode on the TV (the installer walks you through it):
**Settings → System → About →** press **Android TV OS build** 7 times, then **Settings → System → Developer options → USB debugging: on**.

### Undo everything

```sh
curl -fsSL https://raw.githubusercontent.com/melodyLeonard/continuum/main/install.sh | bash -s uninstall
```

This turns every disabled app back on, restores the original home screen and screensaver, and removes Continuum.

### Other options

```sh
install.sh --tv 192.168.1.40     # skip discovery
install.sh --no-home             # install AirPlay only, keep the stock home screen
install.sh --no-debloat          # don't offer to disable apps
install.sh --apk my-build.apk    # install a local build
install.sh --wallpapers ~/Videos/4k-loops   # copy your own 4K screensaver videos
install.sh status
```

## What works

| Feature | Status |
|---|---|
| Mirror a Mac, iPhone or iPad to the TV | ✅ |
| Use the TV as an extended display for a Mac (1080p) | ✅ |
| Sound while mirroring | ✅ |
| Control the TV from iPhone / Mac (touch surface, volume buttons, keyboard on Mac) | ✅ |
| Remote connects almost immediately when opened | ✅ |
| Live 4K screensaver videos (starter set downloads automatically; add your own with `--wallpapers DIR`) | ✅ |
| Cast from an Android phone | ✅ via Google Cast, which is built into Google TV |
| "AirPlay video" from inside apps (QuickTime, Safari video, YouTube app), with the TV remote controlling playback | 🚧 in progress |
| AirPlay music only (no video), ALAC | ⚠️ depends on the TV's audio decoders |
| 4K / Retina extended display | 🚧 planned |
| Apple TV+, iTunes rentals and other copy-protected video **through mirroring** | ❌ not possible, see below |

**Why protected video can't be mirrored.** macOS and iOS only play copy-protected video on screens that pass Apple's HDCP/FairPlay certification, which only Apple licenses. When a non-certified receiver is connected, the Mac blacks out that video on every screen. Watch protected content in the TV's own Apple TV, Netflix or Prime Video app instead. Those play in 4K with Dolby Vision where the TV and the title support it.

## Repository layout

```
install.sh   one-command installer / uninstaller (macOS, Linux)
tv/          Android TV app: home screen, AirPlay receiver, screensaver (Kotlin + C)   GPL-3.0
remote/      Remote for iPhone, iPad and Mac (SwiftUI)                                  MIT
```

### TV app (`tv/`)

- **Home screen.** `MainActivity` shows the hero preview with trailers in a WebView, plus the dock and an app grid. It is registered as a `HOME` activity.
- **AirPlay.** The protocol core is [UxPlay](https://github.com/FDH2/UxPlay) (RAOP, FairPlay mirroring handshake, mDNS TXT records). It is built with the NDK and linked to OpenSSL.
  - `airplay_jni.c` connects the core to Kotlin.
  - Video goes through `MediaCodec` (H.264) into an OpenGL view that corrects the Mac's full-range BT.709 colour. While mirroring, press OK on the remote to cycle through colour modes; the TV remembers your choice.
  - Audio goes through `MediaCodec` (AAC-ELD / AAC-LC) to `AudioTrack`.
  - The TV is advertised through Android's `NsdManager`.
- **Remote keep-alive.** Some TVs (TCL, Hisense…) kill Google's remote service in the background, which makes phone remotes slow to connect. `HomeWatchService` keeps it bound and restarts it within a second.

Build it in Android Studio, or run `gradle assembleRelease` in `tv/` (needs NDK 26 and CMake 3.22).

### Remote (`remote/`)

This is a multiplatform SwiftUI app (iOS 16+, macOS 13+). It speaks Google's Android TV Remote v2 protocol: TLS on ports 6466 and 6467, with protobuf messages.

- Each install creates its own RSA key and self-signed certificate in the Keychain. No key is shipped with the app.
- TVs are found through Bonjour (`_androidtvremote2._tcp`).

Open `remote/TVRemote.xcodeproj` and choose your team under *Signing & Capabilities*. App Store submission notes are in [`docs/APP_STORE.md`](docs/APP_STORE.md).

## Licence

- The TV app (`tv/`) is **GPL-3.0**, because it includes UxPlay (GPL-3.0). Its bundled dependencies keep their own licences: libplist (LGPL-2.1), llhttp (MIT) and playfair.
- The remote (`remote/`) is **MIT**. It contains no GPL code, so it can be distributed on the App Store.
- The installer is GPL-3.0.

## Credits

- [UxPlay](https://github.com/FDH2/UxPlay) by F. Duncanh and contributors, built on RPiPlay.
- [libplist](https://github.com/libimobiledevice/libplist).
- [llhttp](https://github.com/nodejs/llhttp).

<img src="Artwork/AppIcon.png" width="104" alt="">

# Continuum

**Make an Android / Google TV feel like part of the Apple ecosystem.**

Continuum turns any Android TV or Google TV into something that behaves like an Apple TV:

- **AirPlay receiver.** Your TV appears in **Screen Mirroring** on your Mac, iPhone and iPad. You can mirror your screen, or use the TV as an **extended display** for your Mac, with sound.
- **Apple TV–style home screen.** It shows a large preview of the selected app (trailers for Netflix, Prime Video, YouTube, Apple TV and Spotify), a frosted dock and a live 4K screensaver (rainy rooms, koi ponds, jellyfish, fireplaces…).
- **A remote for iPhone, iPad and Mac.** Find nearby TVs automatically, navigate with the touch surface and control volume with the on-screen rocker.
- **Optional clean-up.** It can disable preinstalled apps you don't use. Every change can be undone.

> Continuum is an independent project. It is not affiliated with or endorsed by Apple or Google. AirPlay, Apple TV, iPhone, iPad and Mac are trademarks of Apple Inc.; Android TV and Google TV are trademarks of Google LLC.

## Set up the remote

Open the [remote project](remote/TVRemote.xcodeproj) in Xcode, choose your signing team and run it on an iPhone, iPad or Mac. Connect the TV and remote to the same Wi-Fi network. Select **Choose a TV**, pick your TV and enter the six-character code shown on the TV. Pair each device separately.

### Reconnect to a saved TV

Continuum retries the saved TV when you reopen the remote or Wi-Fi returns. If it stays on **Searching…**, open **Choose a TV** and select the TV again to refresh its address. If discovery fails, enter the TV’s current IP address and tap **Reconnect**.

If the TV repeatedly closes the connection, tap **Pair again** on the touch surface or in settings. Enter the new code on the affected device. Reopening the remote on iPad has been tested. Simultaneous iPhone and iPad control remains unverified.

### Touch surface

| On the touch surface | Result |
| --- | --- |
| Tap or click | Select the highlighted item |
| Hold still, then release | Hold Select for actions supported by the current app |
| Swipe left, right, up or down | Move focus in that direction |
| Drag farther | Move through several items along the first axis of movement |
| Flick and release | Continue for up to three more steps |

### TV volume

Tap **−** or **+** below the touch surface to change TV volume. Hold either button to repeat on iOS or iPadOS 17 and macOS 14 or later. Tap the speaker button at the top left to mute or unmute. The center of the rocker shows the volume or mute state when the TV reports it.

On iPhone and iPad, you can also use the physical volume buttons while the remote is connected and active. The app observes changes in media volume and tries to restore the device's previous level. At minimum or maximum, it moves the level one step inward while active. Audio routes that don't report volume changes can prevent detection. Use the on-screen buttons in that case.

### Mac shortcuts

Drag the window edges to resize the remote. Use the arrow keys to navigate, Return to select, Escape or Delete to go back, H for Home and Space for play or pause. Use = and − for volume and M for mute.

## Set up the TV

**You need:**
- An Android TV or Google TV (Sony, TCL, Hisense, Philips, Chromecast with Google TV and so on).
- A Mac (or a Linux computer) on the **same Wi-Fi** as the TV.
- The TV remote.

### Step 1. Enable developer settings

This lets your computer install Continuum on the TV. You can turn debugging off after setup.

1. On the TV, open **Settings → System → About**.
2. Scroll down to **Android TV OS build**. Select it and press **OK** on your remote **7 times**, until a message says *"You are now a developer"*.

![TV About screen with Android TV OS build highlighted](docs/images/01-tv-about-build.jpg)

3. Press **Back** once and open **Developer options** (it's now under **Settings → System**).
4. Turn on **USB debugging**. (You don't need a USB cable; this setting also works over Wi-Fi.)

![Developer options with USB debugging highlighted](docs/images/02-tv-usb-debugging.jpg)

### Step 2. Build and install

From the repository root, use Gradle 8.7, JDK 17, Android SDK 34, NDK 26.1.10909125 and CMake 3.22.1. Set `ANDROID_HOME` to your SDK directory. A local build uses the Android debug key unless you configure a release keystore.

```sh
(cd tv && gradle assembleDebug)
bash install.sh --apk tv/app/build/outputs/apk/debug/app-debug.apk
```

If you have a [release](https://github.com/melodyLeonard/continuum/releases) with a `continuum-tv.apk` asset, run `bash install.sh` to fetch the latest release instead. Approve debugging on your TV for your computer. Decline optional app cleanup to keep your existing apps enabled.

When you see **Done.**, everything is set up:

![Installer finished in Terminal](docs/images/03-installer-done.jpg)

### Step 3. Connect a device

Your TV now has the new home screen:

![Continuum home screen on the TV](docs/images/04-tv-home.jpg)

1. Your TV's name. This is what you pick from your Mac, iPhone or iPad.
2. Your favourite apps. Move to one and a preview plays in the background, like on an Apple TV.
3. All your other apps, and Settings.

**Show your Mac on the TV:** click the **Control Centre** icon in the menu bar → **Screen Mirroring** → your TV. Or go to **System Settings → Displays**, click **+** and pick your TV:

![Choosing the TV in macOS Displays settings](docs/images/05-mac-mirror.jpg)

- To use the TV as a **second screen** rather than a copy of your Mac, click the TV in **System Settings → Displays** and set **Use as** to **Extended display**.
- **iPhone or iPad:** open **Control Centre** (swipe down from the top-right corner) → **Screen Mirroring** → your TV.
- **Android phone:** use the **Cast** button in apps like YouTube, or **Quick Settings → Screen Cast**. Google TV has this built in.
- **Screensaver:** when the TV is idle, it plays relaxing 4K scenes (rainy rooms, koi ponds, jellyfish, fireplaces) with the time and date. They download to the TV by themselves over Wi-Fi in the first few minutes.
- **Remote on your iPhone, iPad or Mac:** follow the [remote setup instructions](#set-up-the-remote) to build and pair the app.
- **Mirroring colours:** if the colours look slightly off while mirroring, press **OK** on the remote to cycle through the colour modes. The TV remembers the one you choose.

### Undo everything

Run this in Terminal the same way:

```sh
bash install.sh uninstall
```

It turns every app it switched off back on, puts back the TV's original home screen and screensaver, and removes Continuum.

### If something goes wrong

| What you see | What to do |
|---|---|
| "No Android/Google TV found" | Make sure the TV is switched on and on the same Wi-Fi as your Mac, then run the command again. |
| "The TV isn't accepting setup connections yet" | Step 1 isn't finished. Check that **USB debugging** is on. The installer keeps waiting, so you don't need to start over. |
| "Timed out waiting for Allow on the TV" | The Allow box on the TV was missed. Run the command again and press **Allow** on the TV. |
| The TV doesn't appear in Screen Mirroring | Wait 10 seconds and open the list again. If it's still missing, press **Home** on the TV remote once. |
| A movie in the Apple TV app or Netflix goes black while mirroring | That's copy protection, and it can't be bypassed. Watch those in the TV's own Apple TV or Netflix app instead, in 4K. |

### Advanced options

```sh
install.sh --tv 192.168.1.40     # skip searching for the TV
install.sh --no-home             # keep the TV's original home screen, add AirPlay only
install.sh --no-debloat          # don't offer to switch off preinstalled apps
install.sh --wallpapers ~/Videos/4k-loops   # add your own 4K screensaver videos (.mp4)
install.sh --apk my-build.apk    # install a build you made yourself
install.sh status                # show what's installed
```

**Sharper Mac display (Retina mode).** The TV can tell your Mac it is a 4K screen, so macOS offers Retina ("looks like 1080p") modes with noticeably crisper text. Turn it on, then reconnect the TV in your Mac's Displays settings:

```bash
adb shell settings put global continuum_display 4k    # off again: ... continuum_display 1080
adb shell am force-stop app.continuum.tv
```

**Playing a video sent from an app.** Press **OK** or **Play/Pause** to pause, **left/right** to jump 10 seconds, **fast-forward/rewind** to jump 30 seconds, and **Back** to stop. The progress bar on your Mac or iPhone follows along.

## Receiver updates

The receiver now accepts legacy audio-only sessions from macOS Music. The home screen renders trailer previews in a separate window to reduce redraws. For troubleshooting, enable detailed receiver logs with `adb shell settings put global continuum_debug 1` and restart the receiver. Restore the default with `adb shell settings delete global continuum_debug` and restart it again.

## What works

| Feature | Status |
|---|---|
| Mirror a Mac, iPhone or iPad to the TV | ✅ |
| Use the TV as an extended display for a Mac (1080p) | ✅ |
| Sound while mirroring | ✅ |
| Control the TV from iPhone, iPad or Mac with touch and volume controls | ✅ |
| Retry the saved TV connection when the remote opens | ✅ |
| Live 4K screensaver videos (starter set downloads automatically; add your own with `--wallpapers DIR`) | ✅ |
| Cast from an Android phone | ✅ via Google Cast, which is built into Google TV |
| "AirPlay video" from inside apps (Safari, QuickTime, YouTube): the TV streams the video itself at full quality; the sender's controls and the TV remote both work | 🧪 new, being tested |
| AirPlay music (Apple Music, Spotify and others) in lossless ALAC, decoded by the app itself, so it works on any TV | 🧪 new, being tested |
| 4K / Retina extended display (sharper text on a Mac). Off by default, see below | 🧪 new, being tested |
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
- Discovery preserves the network interface for link-local IPv6 addresses.

Open `remote/TVRemote.xcodeproj` and choose your team under *Signing & Capabilities*. App Store submission notes are in [`docs/APP_STORE.md`](docs/APP_STORE.md).

## Licence

- The TV app (`tv/`) is **GPL-3.0**, because it includes UxPlay (GPL-3.0). Its bundled dependencies keep their own licences: libplist (LGPL-2.1), llhttp (MIT) and playfair.
- The remote (`remote/`) is **MIT**. It contains no GPL code, so it can be distributed on the App Store.
- The installer is GPL-3.0.

## Credits

- [UxPlay](https://github.com/FDH2/UxPlay) by F. Duncanh and contributors, built on RPiPlay.
- [libplist](https://github.com/libimobiledevice/libplist).
- [llhttp](https://github.com/nodejs/llhttp).
- [Apple Lossless Audio Codec](https://github.com/macosforge/alac) reference decoder by Apple (Apache 2.0).
- [AndroidX Media3 / ExoPlayer](https://github.com/androidx/media) for AirPlay video playback (Apache 2.0).
- Settings gear from [Material Design Icons](https://github.com/google/material-design-icons) (Apache 2.0).

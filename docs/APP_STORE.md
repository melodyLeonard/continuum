# Publishing the remote on the App Store

The remote (`remote/`) is MIT-licensed and contains no GPL code, so it can go on the App Store.

## Before you submit

1. **Apple Developer Program.** Publishing needs a paid membership ($99/year) at developer.apple.com.
2. **Bundle ID.** The project uses `app.continuum.remote`. Register it, or your own, under Certificates, IDs & Profiles.
3. **Signing.** Open `remote/TVRemote.xcodeproj`, then go to *TVRemote target → Signing & Capabilities → Team*. Leave "Automatically manage signing" on.
4. **Name.** "Continuum" (or "Continuum Remote"). Don't put *Apple TV*, *AirPlay* or *Siri Remote* in the app name or icon; Apple rejects those under guideline 5.2.5.
5. **App Store Connect record.** Create the app (iOS, plus macOS if you want the Mac version) with:
   - **Category:** Utilities.
   - **Privacy:** "Data Not Collected". The app talks only to TVs on your local network.
   - **Privacy policy URL:** required even when no data is collected. A short page in the repo or on GitHub Pages is enough.
   - **Screenshots:** 6.7" and 6.1" iPhone, plus Mac if shipping macOS.
6. **Review notes.** Reviewers won't have your TV. Explain that the app controls Android / Google TVs on the same Wi-Fi using Google's documented remote protocol. Include a short screen recording of pairing and controlling a TV, because reviewers often reject remote apps they can't test.

## What's already in place

- `NSLocalNetworkUsageDescription` and `NSBonjourServices` (`_androidtvremote2._tcp`), so iOS asks for local network access and discovery works.
- `ITSAppUsesNonExemptEncryption = NO`. The app only uses standard TLS from the operating system, which is exempt from export-compliance paperwork.
- A per-install client certificate created in the Keychain. No private key is shipped in the app bundle.
- Icon set in `Assets.xcassets`.

## Ship it

*Product → Archive → Distribute App → App Store Connect → Upload*. Then submit the build in App Store Connect. For the Mac version, archive again with the *My Mac* destination.

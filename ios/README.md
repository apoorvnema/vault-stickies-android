# Vault Stickies for iPhone and iPad

The same app as on Android, written in SwiftUI: a board of sticky notes stored as
Markdown files, synced by the same Rust engine (WebDAV, S3, your computer, or
the computer at home and a server when away). Notes live in
**Files › On My iPhone › Vault Stickies › Sticky**.

## Install without a developer account

You don't need a paid Apple Developer account. You sign the app yourself with a
free Apple ID. Apple then lets it run for **7 days** before it has to be signed
again, with at most 3 such apps on a phone at once. Your notes stay when you
re-sign.

1. **Get the app.** Download `VaultStickies-<version>.ipa` from
   [Releases](https://github.com/apoorvnema/vault-stickies-android/releases/latest).
   For an untagged build: on the
   [Build workflow runs](https://github.com/apoorvnema/vault-stickies-android/actions/workflows/android.yml),
   open the newest green run, then download `Vault-Stickies-iOS` and unzip it.
2. **Install Sideloadly** on your Windows PC or Mac from
   [sideloadly.io](https://sideloadly.io). On Windows, also install iTunes and iCloud
   **from Apple's website** (not the Microsoft Store versions).
3. Connect the iPhone by USB, unlock it and tap **Trust**.
4. In Sideloadly, drop in the `.ipa`, enter your Apple ID and click **Start**.
   It may ask for your Apple ID password and a two-factor code. If it says the
   bundle ID isn't available, open **Advanced options** and tick
   **Change bundle ID**.
5. On the iPhone (iOS 16 or later), go to **Settings › Privacy & Security ›
   Developer Mode**, turn it on and restart.
6. Go to **Settings › General › VPN & Device Management**, tap your Apple ID
   and tap **Trust**.
7. Open **Stickies**. If iOS asks to find devices on your local network, tap
   **Allow**. The app needs this to sync with your computer.

**Every 7 days:** connect the phone and click **Start** again in Sideloadly. You
can also use [AltStore](https://altstore.io) instead of Sideloadly. Its
AltServer (on Windows or Mac) re-signs the app over Wi-Fi by itself while it is
running on the same network.

With a paid developer account ($99/year), a build lasts a year. To ship to
others, use TestFlight.

## Sync

## Where the notes live

On first launch, choose **Use app storage** (Files › On My iPhone › Stickies) or
**Pick a folder**, for example your Obsidian vault in Files › On My iPhone ›
Obsidian or in iCloud Drive. Picking the vault itself uses its `Sticky`
folder. Change it later in **⋯ › Pick a folder** or Settings. With the Vault
Stickies Bridge plugin in that vault, the board shows Obsidian's last sync,
and tapping it (or pulling down) asks Obsidian to sync. When the app also
syncs by itself, it takes turns with Obsidian, as on Android.

## Sync

Open **⋯ › Settings › Sync**. The settings are the same as on Android:

- **WebDAV** or **S3**: the same server and folder as Obsidian's Remotely Save
  or Remotely Sync. Paste the plugin's settings link to fill the form.
- **My computer**: on the computer, open Vault Stickies › Settings › Phones and
  click **Pair a phone**. Then scan the QR code with the iPhone's **Camera** and
  tap the link. Or copy the link and paste it in the app.
- A server plus **Use my computer when nearby**: syncs instantly with the
  computer on the same Wi-Fi, and with the server when you're away.

While the app is open, an edit syncs 2 seconds later. Changes from the computer
arrive at once, and changes from a server within 30 seconds. iOS also lets the
app sync now and then in the background, but iOS decides when.

## Build it yourself (Mac)

```sh
brew install xcodegen
rustup target add aarch64-apple-ios aarch64-apple-ios-sim
./ios/build-rust.sh          # Rust engine → ios/Generated (XCFramework + Swift bindings)
cd ios && xcodegen generate  # → VaultStickies.xcodeproj
open VaultStickies.xcodeproj
```

In Xcode, pick your team under **Signing & Capabilities** (a free Apple ID
works), plug in the phone and press Run. CI (the `ios` job in `.github/workflows/android.yml`)
does the same on GitHub's macOS runners. It runs the unit tests on a simulator
and makes the unsigned `.ipa`.

## Code map

- `VaultStickies/NoteFormat.swift`: parse and compose notes, frontmatter (a port of `NoteFormat.kt`)
- `VaultStickies/NoteStore.swift`: where notes live (app storage, or a folder picked in Files; a vault uses its `Sticky` folder), notes and trash, board order, undo
- `VaultStickies/ObsidianBridge.swift`: the bridge plugin's sync report, the link that asks Obsidian to sync, and taking turns with it (a port of `SyncStatus.kt` and `ObsidianTurns.kt`)
- `VaultStickies/Markdown.swift`: Markdown on cards and in the preview, link cards (a port of `Markdown.kt`)
- `VaultStickies/MarkdownEditor.swift`: the editor's text view: live styling, list continuation, checkboxes, formatting bar (the rules of `EditorState.kt`)
- `VaultStickies/App.swift`: setup screen, `vaultstickies://` links (`pair`, `board`, `new`, `open?note=`), one alert for links
- `VaultStickies/SyncService.swift`: when and how to sync (a port of `CloudSync.kt`), finding the computer with Bonjour
- `VaultStickies/FileFolder.swift`: the notes folder as the Rust engine sees it
- `VaultStickies/*View.swift`: the screens
- `../rust/`: the UniFFI wrapper around the sync engine, shared with Android

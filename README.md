# Vault Stickies for Android

Sticky notes on your phone, stored as plain Markdown in your Obsidian vault.
It is the Android companion of the [Vault Stickies desktop app](https://github.com/apoorvnema/vault-stickies-desktop): both read and
write the same files, so notes show up everywhere after your vault syncs.

Open source under the MIT license. No account, no tracking. Network use: link previews, checking GitHub releases for updates, and syncing with your own server if you set that up.

## Features

- Keep-style board: colored note cards in **Pinned** and **Others** sections,
  search, and a **Take a note…** bar (with a checklist shortcut). Each card has
  a pin button and its edit time; long notes are cut off with a fade so the
  grid stays even, as on the desktop; long-press a card for colors, Pin and Delete.
  Deleting shows **Undo**.
- Drag to reorder, like the desktop board: long-press a card and move it.
  Drop it in the other section to pin or unpin it. New and edited notes go to
  the top. The order is kept on this phone only, as the desktop keeps its own.
- Live Markdown editor, like the desktop sticky: markers such as `**` and `~~`
  are hidden and show (faded) only where the cursor is.
  - Type `[] `, `- `, `# `, `## `, `### ` or `---` at the start of a line.
  - Type `/` for the menu: Text, Heading 1–3, Bulleted list, Checklist,
    Divider, Markdown source.
  - Format bar: bold, italic, strike, highlight, code, bullet, checklist,
    outdent/indent, Markdown source. Ctrl+B/I/T/H/L/M work on a keyboard.
  - Enter continues a list; Enter on an empty item ends it; Backspace at the
    start removes the box, bullet or heading.
  - A pasted link becomes a preview card and is saved as `[Page title](url)`.
- Floating stickies, like the desktop: a note in its own small window over
  other apps. Open one from a card's long-press menu or the editor's ⋮ menu
  (**Open as sticky**), or ⋮ → **New sticky** / **Show stickies** on the board.
  - Drag the title bar to move it; drag the bottom-right corner to resize it.
  - **−** (or double-tap the title) rolls it up to its title bar.
  - **+** opens a new sticky, the pin pins the note, **⋮** has colors,
    **Notes list** and **Delete note**, **×** closes the window (the note stays).
  - Tap the text to type; tap outside to give the keyboard back to the app
    behind it. The same live editor and format bar as in the app; it saves
    as you type.
  - Open stickies, their places and sizes are remembered. While any are
    open, a quiet notification offers **Hide stickies**.
  - Needs **Display over other apps**: the app asks the first time and sends
    you to the setting. Without it, notes open in the app instead.
- Sync by itself with your own WebDAV or S3 server (Settings → Sync), without
  Obsidian: Nextcloud, Koofr, any WebDAV, AWS S3, Cloudflare R2, MinIO…
  It writes the same format as Obsidian's **Remotely Sync** plugin (same paths,
  same end-to-end encryption, same deletion records), so the app, the desktop
  app and Obsidian can all share one server. Paste Remotely Sync's *Export
  settings* link to fill the form in one go.
  - A note you edit syncs about 2 s later; while the app is open it checks
    the server every 30 s; in the background every 15 min (Android's minimum).
  - Edits made on two devices to different parts of a note merge; when they
    clash, both versions are kept (`Title (conflict Pixel 9 …).md`). A note
    deleted on another device goes to Trash here; an edit wins over a delete.
  - Notes in app storage go to `Vault Stickies/Sticky` on the server; a picked
    `MyVault/Sticky` folder goes to `MyVault/Sticky`, where Remotely Sync puts it.
  - Passwords are encrypted with a key kept in Android Keystore.
- **Computer at home, server when away:** with WebDAV or S3 set up, turn on
  **Use my computer when nearby** (or scan the desktop's pairing QR code). On
  the same Wi-Fi the phone syncs straight with the computer; on mobile data, or
  when the computer doesn't answer, it uses the server. Each way keeps its own
  sync state and knows the other's history, so switching never makes conflict
  copies or brings deleted notes back.
- Sync straight with your computer on the same Wi-Fi, with no server or
  account (Settings → Sync → My computer). In the desktop app, open Settings →
  Phones, turn it on and click **Pair a phone…**. Then point the phone's camera
  at the QR code and tap the link (or paste the link). Your edits reach the
  computer about 2 s later; while the app is open, the computer's edits show up
  within a second or two, because the app keeps a request waiting there. Away
  from home it just waits and catches up when you're back. If the computer's
  address changes, the app finds it again on the network (mDNS). The
  connection is encrypted, and the app accepts only the paired computer's
  certificate.
- Or sync through Obsidian, as on the desktop: when the notes are in a vault with
  the [Vault Stickies Bridge](https://github.com/apoorvnema/vault-stickies-obsidian)
  plugin (1.1.0 or later) and Remotely Save, the search bar shows **Synced 5 min
  ago** (or **Sync failed …** / **Syncing…**). Tap it, or pull the list down,
  to sync now: Obsidian opens briefly, runs Remotely Save and (with plugin 1.2.0
  or later) sends you back here, since Android doesn't let it sync in the
  background. The list widget shows the same line under its title. The time
  comes from `.stickies-sync.json`, which the plugin writes after each sync;
  app storage never has one, so the button stays hidden there.
- Updates from inside the app: it checks the GitHub releases at most once a
  day and shows **Version X is available** with an **Update** button.
  ⋮ → **Settings** shows the version, **Check for updates** and the release
  notes. The signed APK downloads into the app's cache and goes to Android's
  installer; the first time, Android asks you to allow installs from Vault
  Stickies. (Versions before 0.2.4 have no updater: install 0.2.4 by hand once.)
- Seven colors (yellow, green, pink, purple, blue, gray, charcoal), pinning,
  and a Trash (`<folder>/.trash`, emptied after 30 days).
- Home-screen widgets (Jetpack Glance):
  - **Stickies**: notes in their colors. When you add it, choose **All
    notes**, **Pinned notes only** or **Unpinned notes only**; tap the title
    later to change it. Tick checklist items in the widget, tap **+** for a new
    note, tap a note to open it.
  - **Sticky note**: one note you pick, like Keep's single-note widget.
- Works with the **Vault Stickies Bridge** Obsidian plugin: in Obsidian on the
  phone, **Open Stickies**, **New sticky** and **Open as sticky** open this
  app. The app leaves a `.stickies.json` marker in a picked folder (only if
  the desktop app hasn't) so the plugin finds it. Remotely Save does not sync
  plugins: copy `.obsidian/plugins/vault-stickies-bridge` to the phone's vault
  and turn it on under Community plugins.

## Setup

1. Install the APK (see below) and open **Vault Stickies**.
2. Choose where notes live:
   - **Use app storage** (works without Obsidian): notes stay in the app's own folder.
   - **Pick a folder**: for example your vault's `Sticky` folder. Picking the
     vault folder itself also works: its `Sticky` folder is used.
3. Long-press the home screen → Widgets → Vault Stickies to add a widget.

The file format is the same either way. Android keeps the folder permission,
so you pick it only once. Switch from the ⋮ menu (**Pick a folder** / **Use app storage**).

## Links

The app opens `vaultstickies://` links (used by the Vault Stickies Bridge Obsidian plugin):

| Link | Opens |
| --- | --- |
| `vaultstickies://board` | the note list |
| `vaultstickies://show` | the stickies that were open, floating |
| `vaultstickies://new` | a new floating sticky |
| `vaultstickies://open?note=My%20Note.md` | that note as a floating sticky |

`show`, `new` and `open` float over the app you came from when **Display over
other apps** is on; otherwise they open in the app.

Without Settings → Sync, syncing is left to your vault sync (for example
Obsidian with Remotely Save). The app reloads notes whenever you open it; widgets reload when you change a
note, when you tap ↻, and every 30 minutes.

## Note format

Same as the desktop app. One `<title>.md` per note:

```markdown
---
color: yellow
cssclasses: [sticky, sticky-yellow]
created: 2026-12-17 09:30
updated: 2026-12-17 09:42
pinned: true
tags: [sticky]
---

Groceries
- [ ] milk
- [x] eggs
```

Other frontmatter keys and the trailing
`%% auto-links:start %% … %% auto-links:end %%` block are kept unchanged.

## Build

Needs JDK 17, the Android SDK (platform 35) with an NDK, and Rust: the sync
engine in `rust/` (the desktop app's `vault-stickies-sync`, wrapped for Kotlin
with UniFFI) is built by Gradle.

```powershell
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
cargo install cargo-ndk
.\gradlew.bat testDebugUnitTest assembleDebug
```

`-PrustAbis=arm64-v8a` builds for one ABI only (quicker while developing).
The JVM tests load the engine built for your machine; with `VS_WEBDAV_URL`
set (for example `wsgidav --port 8091 --root dav --auth anonymous`) they also
sync two folders through that server.

The APK is at `app/build/outputs/apk/debug/app-debug.apk`.

To check the format code against a real folder of notes (prints counts only):

```powershell
$env:VAULT_STICKY_DIR = "C:\path\to\Vault\Sticky"; .\gradlew.bat testDebugUnitTest --rerun-tasks
```

## Install on a phone

- Signed APKs are on the [Releases](https://github.com/apoorvnema/vault-stickies-mobile/releases) page. A signed APK won't install over a debug build (different key): uninstall the debug build first. Notes in a picked vault folder stay; notes in app storage are removed with the app.

- With USB debugging on: `adb install -r app/build/outputs/apk/debug/app-debug.apk`
- Or copy the APK to the phone and open it (allow installs from that app when asked).

## iPhone and iPad

A SwiftUI version with the same notes and sync is in [`ios/`](ios/). It can be installed without a paid developer account by signing it with a free Apple ID (Sideloadly or AltStore). See [ios/README.md](ios/README.md).

## Code map

- `note/NoteFormat.kt`: parse/compose, frontmatter edits (mirrors the desktop `lib.rs`)
- `data/Vault.kt`, `data/Store.kt`: note operations over app storage or a SAF folder, trash
- `sync/`: the app's own sync: settings and Keystore secrets, WorkManager scheduling, the folder handed to the engine, finding the paired computer (`PeerFinder`)
- `rust/`: Kotlin bindings (UniFFI) for the shared Rust sync engine
- `DeepLink.kt`: `vaultstickies://` link parsing
- `ui/`: Compose screens (board, editor, trash)
- `float/`: floating stickies (overlay windows in a foreground service)
- `widget/`: Glance widgets and the checkbox action

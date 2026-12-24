# Cairn for KOReader

A [KOReader](https://koreader.rocks) plugin for reading Cairn articles offline on e-readers. It downloads the unread
articles in your Reads list as EPUB files, with images. When you finish, favourite or archive an article, the next
sync sends that back to Cairn.

It doesn't show your Feed list, and you can't save new articles from it.

## What you need

- An e-reader or other device with KOReader. So far the plugin has only been tested on Linux, in KOReader 2024.11 to
  2026.07.1, not on a physical e-reader. Update KOReader if yours is older than 2024.11.
- A Cairn account with an email address and password.
- If you host Cairn yourself, a server version that can export articles as EPUB. Update the server first if yours is
  older.

## Before you sign in

- **KOReader doesn't check HTTPS certificates, and neither does this plugin.** Someone who can intercept your
  connection could pretend to be the server and read your password and articles. Only sign in and sync on networks you
  trust, not on public Wi-Fi.
- The plugin doesn't store your password. It does store the tokens that keep you signed in, unencrypted, in KOReader's
  settings folder. Anyone who can copy files from the device can use them. If you give the device away, sign out first
  while it is online.

## Install

1. Download `cairn-koreader-v<version>.zip` from the newest KOReader entry on the
   [releases page](https://github.com/andrew-craig/cairn-reader/releases?q=koreader).
2. Unpack it on your computer. It contains one folder, `cairn.koplugin`.
3. Connect the device and copy `cairn.koplugin` into KOReader's `plugins` folder:

   | Device | Folder on the device's storage |
   |--------|--------------------------------|
   | Kobo | `.adds/koreader/plugins` (`.adds` is a hidden folder) |
   | Kindle | `koreader/plugins` |
   | PocketBook | `applications/koreader/plugins` |
   | Android | `koreader/plugins` |

   On other devices, look for the `plugins` folder inside the folder KOReader is installed in. The result should be
   `plugins/cairn.koplugin/main.lua`, without another folder in between.
4. Restart KOReader.

The plugin is in KOReader's top menu: tap the top of the screen, open the Tools tab (crossed tools) and go to the last
page. The rest of this page calls that entry **Cairn**.

## Update

Delete the old `cairn.koplugin` folder, copy in the new one and restart KOReader. Your settings, sign-in and articles
are stored elsewhere and stay.

[CHANGELOG.md](CHANGELOG.md) lists what changed.

## Sign in

1. If you host Cairn yourself, tap **Cairn > Server** and enter its address, for example `https://cairn.example.com`.
   Skip this for cairnreader.app. Enter the final address: the plugin doesn't follow redirects, such as from `http` to
   `https`. To change the server later, sign out first.
2. Tap **Cairn > Sign in** and enter your email and password.

Signing out leaves the downloaded articles on the device. Changes that weren't sent yet are kept, and go out when you
sign in to the same account again.

## Sync

Tap **Cairn > Sync now**. KOReader connects to Wi-Fi if needed. The plugin never syncs by itself. Tap the screen
during a sync to cancel it; the next one continues.

An article **appears** on the device when it is in Reads and you haven't finished or archived it. Each sync downloads
the newest ones first, up to the limit in the settings.

An article **disappears** at the next sync after you finish or archive it, on the device or in another Cairn app. The
same happens when you delete it or move it out of Reads in another app. Its KOReader highlights, notes and reading
position are deleted with it. An article that is open during the sync stays until a later one.

Deleting an article's file in KOReader doesn't change anything in Cairn. The next sync downloads it again. Finish or
archive it to make it go away.

The plugin only removes files it downloaded itself.

## Finish, favourite and archive

These work offline. Cairn gets the changes at the next sync.

- **Finish**: read to the end, or mark the article as finished in KOReader.
- **Favourite**: with the article open, tap **Cairn > Favourite this article**. Tap again to undo.
- **Archive**: with the article open, tap **Cairn > Archive this article**. Tap again before the next sync to undo.

A very short article that fits on one page is at 100% as soon as you open it. The plugin counts it as finished, so the
next sync removes it. To get it back, mark it as unread in another Cairn app.

## Gestures

You can start the actions with a gesture. Go to the settings tab (gear) > **Taps and gestures > Gesture manager**,
choose a gesture, then choose the action:

- under General: **Cairn: sync now**
- under Reader: **Cairn: favourite or unfavourite article** and **Cairn: archive article**

KOReader keeps separate gestures for the file browser and for open books. Open an article before you set the last two.

## Settings

- **Server**: the Cairn server, `https://cairnreader.app` unless you change it.
- **Download folder**: a `Cairn` folder in KOReader's home folder unless you change it. A new folder is used for new
  downloads; articles already on the device stay where they are.
- **Articles per sync**: how many articles to download in one sync, from 1 to 500. The default is 30.

## Troubleshooting

- **There is no Cairn entry in the menu.** Check that `cairn.koplugin` is directly inside `plugins` and restart
  KOReader. Also check that it is turned on under Tools > **More tools > Plugin management > User plugins**.
- **"Could not reach Cairn."** Check the Wi-Fi connection, and whether the network wants you to log in on a web page
  first. If you host Cairn yourself, check the server address. `localhost` means the e-reader itself, not your
  computer.
- **Every article fails with "The download failed."** If you host Cairn yourself, the server is probably too old to
  export EPUB files.
- **"Could not write to the device."** The storage is probably full. Free some space and sync again before you restart
  KOReader: until then, changes you made since are only in memory.
- **"Your session has expired."** Sign in again. This happens when you haven't synced for a few weeks. Your articles
  and unsent changes are kept.
- **Text in square brackets instead of an image.** The image couldn't be loaded, or it is in a format the export
  doesn't support (SVG and AVIF). You see its description instead, or nothing if it has none.
- **"The sync failed."** The details are in `crash.log` in KOReader's folder. Please
  [open an issue](https://github.com/andrew-craig/cairn-reader/issues) with the lines that mention Cairn.

## Uninstall

Under Tools > **More tools > Plugin management > User plugins**, long-press Cairn and choose **Delete plugin and
settings**. Then delete the download folder.

## Licence

The plugin is licensed under the [GNU Affero General Public License v3.0](cairn.koplugin/LICENSE), the same as
KOReader. The `LICENSE` is inside `cairn.koplugin` so that it ships with the plugin.

## Development

See [CLAUDE.md](CLAUDE.md).

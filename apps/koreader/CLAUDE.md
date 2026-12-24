# Cairn KOReader Plugin — Agent Notes

A [KOReader](https://github.com/koreader/koreader) plugin (Lua) for reading Cairn articles offline on e-readers. It
downloads the unread articles in Reads as EPUB files and sends finished, favourite and archive changes back.

## Layout

- `cairn.koplugin/`: exactly what users install, nothing else.
  - `_meta.lua`: name and description. `LICENSE` (AGPL-3.0) ships with the plugin.
  - `main.lua`: menu, dialogs, gesture actions and all messages.
  - `cairn_sync.lua`: one sync, start to finish. No KOReader modules and no user-visible text.
  - `cairn_api.lua`: Cairn's REST API, token refresh, and the error kinds the rest of the plugin acts on.
  - `cairn_store.lua`: settings, session, and per account the index of downloaded articles and the queue of changes.
  - `cairn_device.lua`: what a sync needs from KOReader (open article, finished status, deleting, progress).
- `spec/`: tests. `helper.lua` is a fake Cairn server at LuaSocket's level, so the real API, store and sync code run
  against it. Tests and tooling stay outside `cairn.koplugin`.

## Sync rules

- The order is: send the queue, list all of Reads, remove, download. An article is removed when it is missing from the
  complete list, or is completed or archived in it. Without a complete list nothing is removed.
- Only files in the index are ever removed or replaced, and never the open one. Existing files are never overwritten.
- Index and queue are kept per user ID. A change is queued for the account that owns the file, whoever is signed in.
- Only a JSON reply counts as an answer from Cairn. Anything else (Wi-Fi login page, proxy error) is a network error.
- A network or server error keeps a queued change; a 404 or other 4xx drops it. A lost connection or expired session
  stops the sync; a failing article doesn't.
- Refresh tokens work once: the new one is on disk before the new access token is used. Only a 401 from Cairn ends the
  session.
- A downloaded copy reports "finished" (KOReader status `complete`, or read to 100%) once. Reopening the article in
  another app afterwards sticks. If the user takes it back before the sync, it isn't sent.
- An article whose file was deleted by hand is downloaded again while it is still unread. Finishing or archiving it is
  what makes it go away.
- KOReader doesn't check HTTPS certificates, and the plugin inherits that. Redirects are not followed, so the token
  only goes to the configured server.

## Conventions

- The oldest KOReader version tested is 2024.11. Check that KOReader functions you use exist there: a missing one in
  the menu crashes KOReader.
- Don't rely on the result of `file:flush` to notice a full disk: with LuaJIT's compiler on, it was seen to return true
  after a failed write. Check the file's size, as `Store:flush` does.
- `JSON.decode` turns `null` into a function, so check types rather than truthiness.
- Module names start with `cairn_`: KOReader puts every plugin's folder on one `package.path`.
- Never log tokens or passwords.
- KOReader runs plugins on LuaJIT (Lua 5.1 syntax) and puts the plugin folder on `package.path`. `.busted` does the
  same for tests. Modules KOReader provides, such as `gettext`, have to be stubbed in `package.preload`.
- KOReader's own plugins (`plugins/*.koplugin` in its repo) are the reference for its APIs; there is no other plugin
  documentation. When copying code from another plugin, keep its copyright notice.

## Lint and test

From `apps/koreader`:

```bash
luacheck .
busted
```

Install the tools on Debian/Ubuntu (what CI uses, see `.github/workflows/koreader-checks.yml`):

```bash
sudo apt-get install luajit lua-check lua-busted
```

On macOS:

```bash
brew install luajit luarocks luacheck
luarocks --lua-dir="$(brew --prefix luajit)" --lua-version=5.1 install busted
```

## Release

1. In `CHANGELOG.md`, replace `(unreleased)` with the date, as in `## 0.1.0 (2027-01-31)`, and merge that to `main`.
2. Tag that commit on `main` as `koreader-v0.1.0` and push the tag.

`.github/workflows/koreader-release.yml` then runs the checks and creates a GitHub release with the ZIP. It fails if the
changelog has no dated section for the version. The ZIP holds the tracked files of `cairn.koplugin`, so anything
committed there ships. The tag is the only place with the version: KOReader doesn't use one from `_meta.lua`.

## Run it in KOReader

KOReader's desktop build is the emulator. Plugin work doesn't need a source build; a release is enough.

1. Get KOReader from its [releases](https://github.com/koreader/koreader/releases): the `macos` `.7z` for your chip
   (unpack it and move `KOReader.app` to `/Applications`), or a Linux build.
2. From `apps/koreader`, link the plugin into a separate data folder, so your own KOReader settings stay untouched:

   ```bash
   mkdir -p ~/.koreader-cairn/plugins
   ln -s "$PWD/cairn.koplugin" ~/.koreader-cairn/plugins/cairn.koplugin
   ```
3. Start KOReader with that folder. `KO_HOME` must be an absolute path. On macOS:

   ```bash
   KO_HOME=~/.koreader-cairn EMULATE_READER_W=600 EMULATE_READER_H=800 \
     /Applications/KOReader.app/Contents/MacOS/koreader
   ```

   On Linux, run `koreader` with the same variables.
4. Tap the top of the window, open the Tools tab (crossed tools) and go to the last page: the Cairn entry is there.
   It shows in the file browser and with a book open.
5. To sync with a [selfhost](/infrastructure/docker/selfhost/README.md) build, set Cairn > Server to
   `http://localhost:8099` before signing in.

Restart KOReader to pick up code changes. Plugin errors go to the terminal, as `Error when loading` lines.

If macOS refuses to open the app (it isn't notarized), run
`xattr -dr com.apple.quarantine /Applications/KOReader.app`. To build the emulator from source instead, follow
KOReader's [Building.md](https://github.com/koreader/koreader/blob/master/doc/Building.md).

These steps were checked on Linux with KOReader 2026.07.1. The macOS commands haven't been run on a Mac yet.

# Cairn KOReader Plugin — Agent Notes

A [KOReader](https://github.com/koreader/koreader) plugin (Lua) for reading Cairn articles offline on e-readers. So
far it only adds a Cairn entry to the Tools menu.

## Layout

- `cairn.koplugin/`: exactly what users install, nothing else. `_meta.lua` holds the name and description, `main.lua`
  is the entry point, and `LICENSE` (AGPL-3.0) ships with the plugin.
- `spec/`: unit tests. Tests and tooling stay outside `cairn.koplugin`.

## Conventions

- Keep network, sync and UI code in separate modules, so sync logic can be tested without KOReader.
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

Restart KOReader to pick up code changes. Plugin errors go to the terminal, as `Error when loading` lines.

If macOS refuses to open the app (it isn't notarized), run
`xattr -dr com.apple.quarantine /Applications/KOReader.app`. To build the emulator from source instead, follow
KOReader's [Building.md](https://github.com/koreader/koreader/blob/master/doc/Building.md).

These steps were checked on Linux with KOReader 2026.07.1. The macOS commands haven't been run on a Mac yet.

# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project

DocFetcher is a desktop document-search application for Linux: a Java 21 / SWT GUI that builds
Lucene indexes of local files and mail archives and searches them. It is a mature
SourceForge project; source headers are EPL v1.0 and most classes are authored by the
original developer (Tran Nam Quang).

## Build & compile

- **Java/SWT project.** Java source/target is 21; the JDK `bin` must be on `PATH`.
- **Quick incremental compile check:** `./mill compile` (build file: `./build.mill`).
  Mill only checks that the code compiles; it does **not** produce release artifacts.
- **Clean build (needed to see all warnings, since Mill compiles incrementally):**
  `./mill clean && ./mill compile &> /tmp/build-output-001.txt`
- Build output can be huge — **never read it directly.** Save to a temp file and use
  `grep "\[error\]"` / `grep "\[warn\]"` / `head` / `tail`.
- **Full release build:** `python build.py` (output in `build/`). Requires Python 3.12+,
  `uv` (for the manual) and a JRE, whose path is set in `build-jre.txt`. `build.py compile` builds only the main jar;
  `build.py skip` reuses existing class files.
- **User manual:** `cd doc && python build.py` (uses `uv`; deps in `doc/pyproject.toml`).
  Manual sources are per-locale Markdown under `doc/src/<locale>/`.
- **Server edition:** `python build.py server` produces `build/docfetcher-server/` (runnable
  jar + `lib/` + `web/` + launch/install scripts from `dist/server/`). The `Dockerfile`
  runs that build itself (multi-stage; no JDK needed on the host). `proxmox/docfetcher.sh`
  is the Proxmox VE installer: Debian LXC + bind-mounted node folders, no Docker; it builds
  in the LXC and deploys with `install-ubuntu.sh` (see `proxmox/README.md`). See "Server
  edition" below.
- **Tests:** JUnit 4 (`lib/junit/junit-4.8.2.jar`). `*Test.java` files live next to the
  code they test under `src/`. There is no Mill/`build.py` test target — run them from
  the IDE. Tests that need sample documents use the `TestFiles` enum
  (`src/net/sourceforge/docfetcher/TestFiles.java`) pointing into `dev/test-files/`.
- **No linter/formatter** is configured.

## Running from an IDE

Key points for IntelliJ:

- Main class: `net.sourceforge.docfetcher.gui.Application` (`Main.java` just delegates;
  the real classpath/SWT wiring is done by the launcher scripts in `dist/launchers/`).
- Only Linux x86-64 is supported; the Windows and macOS code was removed. IntelliJ uses a
  `SWT_JAR` path variable pointing at the jar under `lib/swt/`. For command-line builds,
  `build.mill`'s `unmanagedClasspath` recursively collects every non-sources `.jar` in `lib/`.
- VM options supply native libs: `-Djava.library.path="lib/jnotify:lib/jxgrabkey"`
- Add `dist/lang` to the classpath so UI translations resolve.

## Architecture

### Layers (`src/net/sourceforge/docfetcher/`)

- `gui/` — SWT UI. `Application` is the composition root: it loads config, builds the
  three-panel window, and wires `IndexRegistry` / `Searcher` / `FolderWatcher` / `Daemon`
  together. Subpackages: `filter/` (index tree + file-type/size filters),
  `indexing/` (the indexing dialog and config panels), `pref/` (preferences dialog),
  `preview/` (result preview: text / HTML / email).
- `model/` — everything non-UI (indexing, search, filesystem tree). Deliberately has no
  SWT dependency.
- `util/` — general helpers. `util/gui/` holds reusable SWT widgets/helpers.
  `util/annotations/` are **documentation-only** markers with `SOURCE` retention
  (`@Nullable`, `@NotNull`, `@ThreadSafe`, `@Immutable`, `@VisibleForPackageGroup`,
  `@CallOnce`, `@RecursiveMethod`, …) — they compile away and enforce nothing.
- `enums/` — the configuration and i18n system (see below).

### Indexing pipeline (`model/` + `model/index/`)

- `IndexRegistry` owns all `LuceneIndex` instances, persists them, and defines the
  Lucene `Analyzer` (including CJK/`ansj` support). Guarded by a `ReadWriteLock`.
- `IndexingQueue` serializes index create/update/remove work as `Task` objects and
  reports rejections (overlap with registry/queue, invalid update).
- `TreeIndex` is the base; concrete indexes are `index/file/FileIndex` and
  `index/outlook/OutlookIndex`. The `file/` package also handles nested/solid archives
  (zip, 7z via `SevenZipTree`, rar via `RarTree`) and HTML-with-companion-folder pairs.
- `IndexingConfig` carries all per-index options; `PatternAction` implements the
  include/exclude/"detect mime type" regex rules.

### Parsing (`model/parse/`)

`ParseService` is the dispatcher: it maps a file to a `Parser` by extension / MIME type
and returns a `ParseResult` (text + metadata). Each format has its own `Parser`
subclass; many delegate to bundled libraries (PDFBox, POI, Tika, `jericho-html`,
`java-libpst`, `metadata-extractor`). Paging parsers (`PagingPdfParser`,
`PagingChmParser`) support per-page preview highlighting.

### Search (`model/search/`)

`Searcher` opens a `MultiReader` across the selected indexes, parses the query with
`PhraseDetectingQueryParser`, and returns `ResultDocument`s. `HighlightService` produces
the highlighted `HighlightedString` snippets shown in previews. `WebQuery` /
`Py4jHandler` back the optional web interface (Python client under `dist/py4j`,
`dist/search.py`).

### Folder watching & the daemon

- In-process: `FolderWatcher` + `SimpleJNotifyListener` use jnotify to re-index changed
  folders while DocFetcher runs.
- Out-of-process: `model/Daemon` cooperates with a small native watcher (C++ sources in
  `src-daemon/linux`, prebuilt binary in `dist/daemon/`) that records folder changes to
  `.indexes.txt` next to the index directory while DocFetcher is *not* running.

### Configuration & i18n (`enums/`)

`util/ConfLoader` loads/stores plain-text `key=value` files by reflecting over nested
enums that implement `Loadable` (read-only) or `Storable` (read/write). The containers:

- `ProgramConf` — application-wide, **not** user-modifiable at runtime; defaults
  hardcoded so a corrupted file can't break the program. Grouped as `Bool` / `Int` /
  `Str` / `IntArray` / `StrList`. Backed by `dist/program-conf.txt`.
- `SettingsConf` — user-modifiable UI state (window bounds, column widths/order, sash
  weights, fonts, …).
- `SystemConf` — build-time constants (`Loadable` only).
- `Msg` — every translatable UI string is an enum constant with an English default and
  a translator comment. At runtime `Msg.loadFromDisk()` overlays a `ResourceBundle`
  named `Resource` (the `dist/lang/Resource_<locale>.properties` files). `MsgWriter`
  regenerates the base `Resource.properties` from the enum; `MsgMigrator` helps port
  old translation files.

### Patched third-party sources compiled into the build

`src/org/apache/tika/**` (~230 files) is a vendored, modified copy of Tika compiled
directly into DocFetcher. Treat it as external code: prefer changing DocFetcher code
over editing it. `build.py`'s `skip_classes` also references a `net.sourceforge.docfetcher.man`
package that no longer exists in `src/` — the manual now builds via `doc/build.py`.

### Server edition (`net.sourceforge.docfetcher.server`)

A headless entrypoint that reuses the `model/` layer and serves a web UI + JSON API over
the same Lucene indexes the desktop app builds.

- `server/Main` — bootstraps like `gui/Application.main` (SystemConf, `AppUtil.Const`,
  `Msg.loadFromDisk`, `program-conf.txt`) but creates **no** SWT `Display`, loads the
  `IndexRegistry` headless, then starts `server/WebServer`. Index dir resolution:
  `-Ddocfetcher.indexParentDir`, then `misc/paths.txt`, then `AppUtil.getAppDataDir()`
  (honours `DOCFETCHER_HOME`).
- `server/WebServer` — JDK `com.sun.net.httpserver` (no new deps); path routing, static
  files from `dist/web/`, exceptions → JSON. `server/ApiHandlers` has the endpoint logic
  (`/api/search`, `/api/indexes` CRUD, `/api/index-tree` (lazy folder tree per index),
  `/api/preview`, `/api/file`, `/api/indexing/status`). Search scope: `types` / `indexes`
  params, plus repeated `folders` params (document-uid prefixes from `/api/index-tree`)
  wired through `WebQuery.setIncludedFolders` → `PrefixQuery` on `Fields.UID` in
  `Searcher.search(WebQuery)`.
  `server/IndexingProgressTracker` subscribes to the `IndexingQueue` for progress;
  `/api/indexing/status` returns compact errors (no stack traces), full detail comes from
  `/api/indexing/errors?id=<indexId>`. Performance: index ids and per-index document counts
  are cached (counts dropped via `FinishListener` when a task ends), static files use
  `ETag`/304, JSON over 512 bytes is gzipped when the client accepts it.
  `server/Json` is a tiny hand-rolled writer.
- `server/AutoIndexer` works on startup and every `DOCFETCHER_UPDATE_INTERVAL` minutes
  (polling; the server doesn't use `FolderWatcher`): it creates indexes for the folders in
  `DOCFETCHER_AUTO_INDEX` and, if the interval is set explicitly, updates all indexes. The
  Proxmox installer sets only the interval; indexes are created by hand in the web UI.
  Empty folders are skipped so an unmounted disk doesn't wipe its index. On shutdown `Main`
  waits for the indexing worker, which saves partial progress.
- **SWT decoupling:** `model/UncaughtErrorHandler` is a pluggable sink for non-fatal model
  errors. `gui/Application` installs a handler that opens the stacktrace window (the old
  inline `ParseService` behaviour); `server/Main` installs a log-only one. `ParseService`
  and `IndexRegistry` no longer reference SWT directly for these paths;
  `AppUtil.hasDisplay()` guards the rest.
- Config: `ProgramConf` gained `WebServerHost/Port/Threads`, `WebAllowIndexEditing`,
  `WebAllowFileDownload` (documented in `dist/program-conf.txt`). A server-only
  `server-conf.txt` next to the launcher overrides `program-conf.txt` / the shared config.
- **Locale**: the JVM must run with a UTF-8 locale or `sun.jnu.encoding` falls back to ASCII
  and files/folders with non-ASCII names are skipped during indexing. The systemd unit,
  `docfetcher-server.sh` and the `Dockerfile` all set `LANG`/`LC_ALL=C.UTF-8`;
  `server/Main` logs `Charsets: … sun.jnu.encoding=…` at startup.
- Run from IDE: main class `net.sourceforge.docfetcher.server.Main`, add `dist/lang` to the
  classpath (as with the GUI); no `java.library.path` needed. Browse `http://localhost:28835/`.

## Notes

- `website/` is being removed from this repo (see `git status`); don't invest in it.
- `lib/` vendored jars: `lib/Library inter-dependencies.txt` and
  `lib/How to add libraries to this folder.txt` explain the layout;
  `lib/excluded_jar_patterns.txt` / `lib/license_patterns.txt` drive the release build.

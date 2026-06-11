# Feature 26 — Operation Health: Workflow Smoothness Overhaul

> Paste this into a Claude Code session opened at the Bintro project root.

---

## Context

No new capabilities in this feature. This is a stability-and-smoothness pass over
the existing workflow — fixing freezes, dead waits, the broken themes, and rough
edges that make the app feel unpolished. Think patch notes, not feature notes.

The issues, in order of user-perceived impact:

1. **The Run pipeline blocks all feedback** — results appear only after every
   clip finishes, there is no Cancel, and when Msty is offline every clip
   individually burns a connection timeout before falling back.
2. **The UI thread freezes** during footage scanning and script parsing.
3. **Themes are broken** (the known bug from features 19+20) and don't persist
   across launches.
4. **Export is opaque** — hardcoded output location, indeterminate progress for
   what can be many GB of copying, and an NPE edge case.
5. **Review-phase friction** — arrow-keying through the clip table thrashes the
   video player; FDX script edits reload the whole WebView and lose scroll
   position.
6. Assorted robustness and repo hygiene.

Work through the parts in order. `mvn compile` must pass after every part.

---

## Part 1 — Run-pipeline responsiveness

### 1a. Backend preflight (kills the worst dead wait)

Today, if Msty is unreachable, **every clip** pays the HTTP failure path:
`SceneMatcher` falls back per-clip, and `VisualMatcher` extracts and base64-encodes
frames *before* discovering the backend is down — pure wasted work, clip after clip.

Fix in `MainController.onRun()` (or a small new `matching/BackendProbe.java`):

- Before the per-clip loop, make **one** cheap request to the backend
  (`GET {ai.backend.url}/models` with a short 3s timeout).
- If it fails, set a per-run flag. While the flag is set:
  - `SceneMatcher` calls go straight to `LocalSceneMatcher` (add a
    `match(...)` overload or constructor flag that skips HTTP).
  - `VisualMatcher` is skipped entirely — **do not extract frames**; the clip
    gets `MatchResult(0, 0.0)` immediately.
- Surface it once in the status label and transcript log:
  `"AI backend offline — using keyword matching (visual clips will be Unmatched)."`
- Also preflight whisper: if `whisper.binary.path` or `whisper.model.path` is
  missing or the files don't exist, fail the run **up front** with one clear
  status message instead of letting all N clips fail identically.

### 1b. Incremental results

`onRun()`'s `Task` currently returns the full row list at the end; the table is
empty until the last clip finishes. Change the task to `Task<Void>` and publish
each row as it completes:

```java
ClipMatchViewModel vm = new ClipMatchViewModel(clip, transcript,
    result.sceneNumber(), scenesSnapshot, matchType);
Platform.runLater(() -> {
    clipTable.getItems().add(vm);
    refreshExportNames();
});
```

- Clear `clipTable` items at run start (replacing the placeholder rows).
- Call `refreshScriptView()` on the FX thread after each row lands (cheap for
  PDF gutter bars; for FDX see Part 5b first) — or throttle it to every 3rd row
  if it visibly flickers.
- `setOnSucceeded` now only re-enables buttons and enables Export if the table
  is non-empty.

The user can start reviewing matches while later clips are still processing.

### 1c. Cancel button

- Add a **Cancel** button to the toolbar next to Run (FXML + `@FXML` field),
  visible/enabled only while a run is in flight.
- Wire it to `task.cancel()`. Inside the loop, check `isCancelled()` at the top
  of each iteration and `return null` if set.
- `Transcriber` must become interruptible: keep a reference to the running
  whisper `Process` and replace `proc.waitFor()` with a loop of
  `proc.waitFor(500, MILLISECONDS)` that checks `Thread.interrupted()` and calls
  `proc.destroyForcibly()` when interrupted. Also add an overall per-clip
  timeout (default 5 minutes, config key `whisper.timeout.seconds`) so a hung
  whisper can never stall a run forever.
- On cancel: status `"Analysis cancelled — N of M clips processed."`, rows
  already published stay in the table, and Export is enabled if any row exists.

### 1d. Transcript cache

Re-running analysis re-transcribes every clip from scratch — painful when the
user just wants to re-match after fixing Msty.

- Add an in-memory cache in `Transcriber` (or a small `TranscriptCache` class):
  `Map<String, String>` keyed by `absolutePath + "|" + lastModified + "|" + length`.
  A `static` map is fine — transcripts are small.
- On hit, log `"[clip.mov] (cached transcript)"` to the transcript log and skip
  audio extraction + whisper entirely.
- Matching always re-runs (it's the part the user may want to redo).

---

## Part 2 — Get blocking work off the FX thread

### 2a. Footage scanning

`loadFootageFolder()` calls `MediaScanner.scanFolder()` synchronously on the FX
thread. Every file is probed with `FFmpegFrameGrabber` — on a card with dozens
of clips the window beachballs and the "Scanning footage…" status never paints.

- Wrap the scan in a `Task<List<Clip>>` on a daemon thread (same pattern as
  `loadPdfInBackground`).
- Disable `selectFootageButton` and `runButton` while scanning; re-enable in
  `setOnSucceeded`/`setOnFailed`.
- Move the post-scan UI updates (`rebuildClipTableFromScan`, status,
  `updateRunEnabled`, counts) into `setOnSucceeded`.
- Progress: have `MediaScanner` accept an optional `BiConsumer<Integer,Integer>`
  (current, total) callback so the status label can show
  `"Probing clip 12 of 48…"`. Default no-op overload keeps the CLI entry point
  working.

### 2b. Script parsing

`loadScriptFile()` runs `ScriptParser.parse()` on the FX thread. PDFBox text
extraction on a 120-page script takes long enough to freeze the window.

Same treatment: `Task<List<Scene>>`, status `"Parsing script…"`, all UI updates
in `setOnSucceeded`. The existing `loadPdfInBackground` and
`buildPositionIndexInBackground` calls move inside `setOnSucceeded` too.

### 2c. Skipped-file visibility

`MediaScanner` silently drops files that fail to probe (stderr only). Return the
skip count to the UI:

```java
public record ScanResult(List<Clip> clips, int skipped) { }
```

Status after scan: `"Loaded 46 clip(s) from A001 (2 skipped — see log)."` Append
the skipped filenames + reasons to the transcript log so they're discoverable.

---

## Part 3 — Fix themes (the known bug) and persist them

### 3a. Diagnose, then fix coverage

Themes broke when features 19+20 merged. `theme.css` only themes `.bintro-*`
classes plus `.root` and `.scroll-bar` — but the layout now nests everything
inside `SplitPane`s and a `TabPane`, whose **default modena backgrounds paint
over the themed root**. Switching to Dark changes the toolbar and status bar
while the entire center stays light.

First verify: run the app, switch to Dark, note which regions stay light. Then
add coverage rules to `theme.css` (base + one override block per theme):

```css
/* Containers must not paint over the themed root */
.split-pane { -fx-background-color: transparent; -fx-padding: 0; }
.split-pane > .split-pane-divider { -fx-background-color: #e0e0e0; -fx-padding: 0 1 0 1; }
.bintro-tab-pane > .tab-content-area { -fx-background-color: transparent; }
.bintro-clip-table .placeholder .label { -fx-text-fill: #999999; }
.bintro-clip-table > .virtual-flow > .clipped-container > .sheet { -fx-background-color: transparent; }
```

```css
.theme-dark .split-pane > .split-pane-divider { -fx-background-color: #3a3a3c; }
/* …navy: #253a5a, forest: #304838 */
```

- Give `transcriptLog` a style class (`bintro-transcript`) in the FXML and theme
  the `.text-area` and `.text-area .content` backgrounds/text for all four themes.
- Theme the `ProgressBar` track/bar per theme (it's currently default modena).
- The script WebView, PDF viewer pages, and `VideoPlayerPanel` intentionally
  stay unthemed (paper-white script, dark player) — leave them, but the PDF
  viewer's `ScrollPane` chrome around the pages should get a
  `.pdf-page-viewer` background rule per theme so the gutter area doesn't glare
  in dark themes.
- Verify all four themes switch live via the View menu **and** ⌘1–⌘4.

### 3b. Persist theme across launches

`App.activeTheme` resets to `"light"` every launch. Use `java.util.prefs`:

```java
private static final Preferences PREFS = Preferences.userNodeForPackage(App.class);
// in setActiveTheme(): PREFS.put("theme", theme);
// static initializer / start(): activeTheme = PREFS.get("theme", "light");
```

### 3c. Theme all open windows

`wireThemeMenu`'s listener only restyles the current scene. Multi-window users
(File → New Project) get inconsistent windows. After `App.setActiveTheme(...)`,
apply to every open window:

```java
for (Window w : Window.getWindows()) {
    if (w.getScene() != null) App.applyActiveTheme(w.getScene());
}
```

---

## Part 4 — Export flow

### 4a. User-chosen output directory

`onExport()` hardcodes `new File(footageFolder.getParentFile(), "Bintro_Output")`.
Two problems: the spec says the output directory is user-chosen, and
`getParentFile()` returns null when the footage folder is a volume root → NPE.

- Show a `DirectoryChooser` ("Choose Export Destination") with the initial
  directory set to the footage folder's parent when available.
- Remember the choice for the session; re-exports reuse it without re-asking
  (add a "…" affordance later if needed — out of scope).
- Export into `<chosen>/Bintro_Output/` so a careless pick can't scatter scene
  folders across someone's Desktop.

### 4b. Real progress + log feedback

Copying raw footage is the longest operation in the app and currently shows an
indeterminate bar. Add a progress callback to `Exporter.export(...)`
(`BiConsumer<Integer,Integer>` — files done, total) and publish:
`"Copying 03_002.mov (14 of 48)…"` with `progressBar` set to `done/total`.
Keep a no-callback overload for compatibility.

### 4c. Collision safety for custom names

User-typed export names hit `Files.copy(..., REPLACE_EXISTING)` and silently
clobber. If a custom-named target already exists, append `_2`, `_3`, … instead
of overwriting, and note the adjustment in `rename_log.csv`'s New Filename
column (it already records the final name — just make sure it's the adjusted one).

### 4d. "Open Folder" on completion

In the export-complete `Alert`, add an **Open Folder** `ButtonType` alongside OK
that reveals the output directory:

```java
if (java.awt.Desktop.isDesktopSupported()) {
    java.awt.Desktop.getDesktop().open(outputDir);
}
```

Guard with a try/catch — failure to open is non-fatal.

---

## Part 5 — Review-phase polish

### 5a. Debounce the video player

The table-selection listener calls `videoPlayer.load(newVm.clip())` on every
selection change. Arrow-keying down 20 rows constructs and disposes 20
`MediaPlayer`s. Debounce with a `PauseTransition`:

```java
private final PauseTransition videoLoadDebounce = new PauseTransition(Duration.millis(250));
// in the listener, instead of load():
videoLoadDebounce.setOnFinished(e -> videoPlayer.load(newVm.clip()));
videoLoadDebounce.playFromStart();
```

Panel visibility/divider changes stay immediate — only the media load is
deferred. Selecting null stops the transition and the player as today.

### 5b. Preserve FDX script scroll position

`refreshScriptView()` reloads the entire WebView document on every scene-number
edit — visible flash and scroll position lost. Before `loadContent`, capture
`window.scrollY` via `executeScript`; in a one-shot `SUCCEEDED` listener (or the
existing one), restore with `window.scrollTo(0, y)`. Wrap both in try/catch and
degrade to current behavior.

---

## Part 6 — Small robustness fixes

1. **`App.main` icon NPE risk**: `App.class.getResource("/images/bintro.icns").getPath()`
   NPEs if the resource is missing and `.getPath()` is wrong inside a packaged
   JAR. Null-check the URL and skip the property when absent.
2. **`onMenuQuit` / window close**: `Platform.exit()` from the menu bypasses the
   `WINDOW_CLOSE_REQUEST` handler, so `disposeOnClose()` never runs. Call
   `disposeOnClose()` before `Platform.exit()`.
3. **Run-state guard**: prevent starting a second run while one is in flight
   (currently impossible via the disabled button, but `onExport` is also
   reachable from the File menu while a run is active — disable that `MenuItem`
   during runs and exports).

---

## Part 7 — Repo hygiene

1. Delete the stale Gradle leftovers: `build/`, `gradle/` (the project is
   Maven-only; `.gitignore` should cover `target/` already — verify).
2. Update `CLAUDE.md`:
   - Add prompt-table rows for features 23, 24, 25 (already in `prompts/` but
     missing from the table) and this feature 26.
   - Remove the "themes have a bug — pending fix" notes once Part 3 is verified.
   - Document the new config key `whisper.timeout.seconds` and the export
     destination chooser behavior.
3. Add `whisper.timeout.seconds=300` to `config.properties.example` with a
   comment.

---

## Constraints

- Java 17, JavaFX 17.0.11, Maven — no new dependencies
- All processing stays local; no cloud calls
- Original footage files are never moved or deleted
- Do not change the output folder format (`Scene_NN/`, `Unmatched/`, `rename_log.csv`)
- `mvn compile` and `mvn test` must pass after every part

## Done when

- With Msty stopped, a 10-clip run completes in roughly transcription time —
  one "backend offline" notice, no per-clip timeouts, no frame extraction
- Rows appear in the table one-by-one during a run; Cancel stops within ~1s,
  kills any running whisper process, and keeps completed rows
- Re-running immediately after a run skips transcription (cache hits visible
  in the transcript log)
- Selecting a large footage folder or a long PDF script never freezes the
  window; status text updates while it works
- All four themes restyle the entire window (dividers, tab content, transcript
  area, progress bar) live, and the chosen theme survives an app restart
- Export asks for a destination once, shows per-file progress, never NPEs on a
  volume-root footage folder, never silently overwrites a custom-named file,
  and offers Open Folder on completion
- Holding arrow-down in the clip table scrubs smoothly with no player thrash
- Editing a scene number with an FDX script loaded keeps the script view's
  scroll position
- `build/` and `gradle/` are gone; `CLAUDE.md`'s feature table matches `prompts/`
- `mvn compile` and `mvn test` pass

# Bintro — Project Context

> This file is read automatically at the start of every Claude Code and Cowork session.
> It reflects the **current** state of the codebase. Update it after each major feature.

---

## What is Bintro?

Bintro is a desktop application for Mac and Windows that helps video editors and DITs (Digital Image Technicians) organize raw footage during the import process. The user provides a folder of raw clips and a screenplay. Bintro transcribes each clip, matches it to the correct scene in the script, and sorts the footage into labeled folders — ready for import into an editing application.

## Core User Workflow

1. User opens Bintro → Welcome screen appears
2. User clicks "New Project" → Main window opens
3. User selects a folder of raw footage clips (Select Footage)
4. User uploads a screenplay (.pdf or .fdx) (Select Script)
5. User clicks Run → pipeline begins:
   - Extracts clip metadata (filename, timecode, duration) via JavaCV
   - Transcribes audio using whisper.cpp (local, no internet)
   - Clips with usable dialogue → matched via Qwen 2.5 (Msty)
   - Clips with no/minimal dialogue → matched visually via Gemma 4 (Msty, frame extraction)
   - Falls back to keyword overlap matching if Msty is unreachable
6. Results populate the review table (clip → scene number, editable)
7. User reviews matches, corrects mismatches, edits export names if needed
8. User clicks Export → chooses a destination folder (asked once per session; output goes to `<chosen>/Bintro_Output/`) → clips copied to scene folders with per-file progress, rename_log.csv written, completion alert offers "Open Folder"

## Tech Stack

| Layer | Technology |
|---|---|
| Language | Java 17 |
| UI | JavaFX 17.0.11 |
| Build tool | Maven (`mvn javafx:run` to run, `mvn compile` to compile) |
| Video / metadata | JavaCV (FFmpeg bindings) |
| Transcription | whisper.cpp — local subprocess via ProcessBuilder |
| Script parsing — PDF | Apache PDFBox 3.0.5 |
| Script parsing — FDX | Custom XML parser |
| AI matching (dialogue) | Qwen 2.5 via Msty local backend (OpenAI-compatible API) |
| AI matching (visual) | Gemma 4 via Msty local backend (vision API) |
| AI fallback | LocalSceneMatcher — keyword overlap, no network required |

## Build Commands

```bash
mvn javafx:run       # run the app
mvn compile          # compile only
mvn test             # run tests
mvn package          # build fat JAR
mvn clean javafx:run # clean + run
```

**Not Gradle.** There is no `build.gradle`. The project was migrated from Gradle to Maven. Do not reference Gradle commands.

## Project Structure

```
bintro/
├── pom.xml
├── mvnw / mvnw.cmd              # Maven wrapper
├── config.properties            # gitignored — copy from config.properties.example
├── config.properties.example
├── whisper/
│   ├── whisper                  # compiled whisper.cpp binary (Mac)
│   └── models/
│       └── ggml-base.en.bin     # whisper model (gitignored — too large)
├── prompts/                     # Claude Code session prompts (feature history)
└── src/main/
    ├── java/com/bintro/
    │   ├── App.java             # JavaFX entry point + theme management
    │   ├── Config.java          # static property loader
    │   ├── RecentProjects.java  # Preferences-backed recent-project list (+ seeds)
    │   ├── export/
    │   │   ├── ClipMatch.java
    │   │   └── Exporter.java
    │   ├── matching/
    │   │   ├── LocalSceneMatcher.java
    │   │   ├── MatchResult.java
    │   │   ├── MatchType.java
    │   │   ├── SceneMatcher.java
    │   │   └── VisualMatcher.java
    │   ├── media/
    │   │   ├── Clip.java
    │   │   ├── MediaScanner.java
    │   │   └── ThumbnailExtractor.java
    │   ├── parser/
    │   │   ├── PositionAwareTextStripper.java
    │   │   ├── Scene.java
    │   │   ├── ScenePositionIndex.java
    │   │   ├── ScriptElement.java
    │   │   └── ScriptParser.java
    │   ├── project/
    │   │   └── ProjectFile.java      # .bintro save/open (hand-rolled JSON)
    │   ├── transcription/
    │   │   └── Transcriber.java
    │   └── ui/
    │       ├── ClipMatchViewModel.java
    │       ├── LoadingAnimation.java # branded logo-boil loader (loading.mp4)
    │       ├── MainController.java
    │       ├── PdfPageViewer.java
    │       ├── ScriptRenderer.java
    │       ├── ScriptViewBridge.java
    │       ├── VideoPlayerPanel.java
    │       └── WelcomeController.java
    └── resources/
        ├── css/theme.css
        ├── fonts/Fragmentcore.otf
        ├── fxml/
        │   ├── MainView.fxml
        │   └── WelcomeView.fxml
        ├── images/bintro-logo.png
        └── media/
            ├── loading.mp4          # branded loader (white-on-#121214, H.264)
            └── loading-poster.png   # loader/completion fallback still
```

## Key Source Files

### `App.java`
JavaFX entry point. Owns the **single application window** and navigation, plus theming:
- `primaryStage()` — the one persistent stage; the app never spawns secondary windows.
- `navigate(fxml)` — swaps the scene's root in place (preserving window size + full-screen state), reapplies the theme, returns the new controller. `setActiveCleanup(Runnable)` registers the outgoing view's teardown (run on navigate-away and on app close).
- `applyActiveTheme(Scene)` — the app is **dark-only**; this locks `theme-dark` onto the scene root (idempotent), then `applyCss()` + `layout()`.
- `attachThemeStylesheet(Scene)` — attaches `theme.css` to a scene if not already present.
- Loads `Fragmentcore.otf` brand font on startup. Window is resizable (so full-screen works from any screen and persists); default 1100×720.

### `Config.java`
Static property loader. Lookup order: `$user.dir/config.properties` → JAR directory → classpath. Methods: `get(key)`, `get(key, default)`.

### `parser/Scene.java`
```java
public record Scene(int sceneNumber, String heading, String fullText, List<ScriptElement> elements)
```

### `parser/ScriptElement.java`
```java
public record ScriptElement(ElementType type, String text)
// ElementType: SCENE_HEADING, ACTION, CHARACTER, DIALOGUE, PARENTHETICAL, TRANSITION, OTHER
```

### `parser/ScriptParser.java`
Dispatches by extension. PDF: PDFBox text extraction + heuristic classification. FDX: XML parsing. Character name detection: ALL CAPS, 2–40 chars, not a slugline, doesn't end with "TO:", next line is dialogue/parenthetical.

### `parser/PositionAwareTextStripper.java`
Extends PDFBox `PDFTextStripper`. Overrides `writeString()` to capture `TextChunk(page, y, x, text)` for every text string, used to position gutter bars at exact script line positions.

### `parser/ScenePositionIndex.java`
Built from PDF + parsed scenes. Maps scene numbers to `{headingPage, headingY, List<LinePosition>}`. Has `findTranscriptSpan(sceneNumber, transcript)` → `float[]{startPage, startY, endPage, endY}`. As of feature 32 it's hardened for shooting-script formatting: `canonicalize(...)` folds curly quotes/apostrophes/dashes to ASCII before tokenizing/normalising (so a script's `'`/`—` align with whisper's straight punctuation), and `isNoiseLine(...)` drops standalone margin scene-numbers / page-numbers (`"20"`, `"25."`, `"12A"`) from scene bodies so they don't break transcript alignment.

### `media/Clip.java`
```java
public record Clip(File file, String filename, Duration duration, String timecode)
```

### `media/MediaScanner.java`
Scans folder for video files (`.mp4`, `.mov`, `.mxf`, `.avi`, `.r3d`). Uses `FFmpegFrameGrabber` to probe duration and timecode metadata.

### `transcription/Transcriber.java`
Extracts 16kHz mono WAV via JavaCV → runs whisper.cpp subprocess with `--output-txt --no-timestamps` → reads `.txt` output → cleans up temp files.

### `matching/SceneMatcher.java`
Calls Msty at `POST {ai.backend.url}/chat/completions` with Qwen 2.5. OpenAI-compatible request format. Falls back to `LocalSceneMatcher` if backend unreachable or config missing. Parses scene number from `choices[0].message.content`.

### `matching/LocalSceneMatcher.java`
Keyword overlap scoring (stop words filtered). Returns highest-scoring scene. Used as offline fallback — always available.

### `matching/VisualMatcher.java`
Extracts N evenly-spaced frames via `FFmpegFrameGrabber`, encodes as base64 JPEG, sends to Gemma 4 via Msty using OpenAI vision format. Used for clips with no usable transcript (blank or < 5 words).

### `matching/MatchType.java`
```java
public enum MatchType { DIALOGUE, VISUAL }
```

### `matching/MatchResult.java`
```java
public record MatchResult(int sceneNumber, double confidence)
```

### `export/ClipMatch.java`
```java
public record ClipMatch(Clip clip, int sceneNumber, String exportName)
```

### `export/Exporter.java`
Groups clips by scene, copies to `Scene_NN/` or `Unmatched/` folders. Renames to `01_001.mp4` format (or user-typed name if customized). Never overwrites: colliding user-typed names get `_2`/`_3`… suffixes. Optional `Exporter.Progress` callback reports (done, total, filename) per copy. Writes `rename_log.csv` with original name, new name, scene number, heading, duration, export time.

### `ui/MainController.java`
Two-phase pipeline controller. Phase 1: scan → transcribe → match → populate TableView. Phase 2: export on user confirmation. Has `@FXML` fields for toolbar buttons, clip TableView, scene ListView, status label, progress bar, WebView/PdfPageViewer, VideoPlayerPanel. (The app is dark-only — no theme switcher.)

As of feature 27 the center is a `StackPane` (`centerStack`) with three layers: the comparison workspace (`workspaceSplit`), a dedicated **setup screen** (`setupPane` — two click/drop zones for footage + script and a Run button), and a **full-window loading overlay** (`loadingOverlay` with `overlayStatusLabel` + `overlayProgressBar` + Cancel) shown while analysis runs. `showSetup()` / `showWorkspace()` / `setLoadingOverlayShown()` drive the transitions; the toolbar is hidden on the setup screen. View → "Edit Footage / Script…" (`onShowSetup`) returns to the setup screen. The setup zones reuse the existing `onSelectFootage` / `onSelectScript` handlers and window-level drag-and-drop; `updateSetupZones()` reflects loaded state.

As of feature 29 the workspace left column is a vertical `SplitPane` (`leftVerticalSplit`): the footage table on top and a docked video preview (`videoSlot`) below it (bottom-left). The slot is collapsed (divider at 1.0) until a clip row is selected, then opens to `VIDEO_DIVIDER_OPEN`; the floating pop-out window from feature 27 was removed.

Feature 30 (demo polish) adds: `onToggleFullScreen` (View → Full Screen, ⌘⇧F) toggling `Stage.setFullScreen`; a lazily-built **keyboard-shortcuts overlay** (`onShowShortcuts`, Help → Keyboard Shortcuts, ⌘/); a **completion card** (`showCompletionFlourish`) shown from `finishRun` on success; a branded loader injected into the loading overlay (started/stopped in `setLoadingOverlayShown`); `loadProject(footage, script)` used by the welcome screen to reopen a recent; and `RecentProjects.record(...)` called when a run starts.

Feature 31 (demo polish 2) adds the **File menu project actions**: `onBackToMainMenu` (File → Main Menu, ⌘M — opens a fresh welcome window and closes the current one, ignored mid-run), `onSaveProject` (File → Save Project, ⌘S — writes a `.bintro` via `ProjectFile`, gated on Run readiness, records to recents), and a working `onMenuOpenProject` (reads a `.bintro` and calls `openProject(...)`). `openProject(ProjectFile)` loads the saved footage+script and, via `applyPendingRestoreIfReady()` once both finish loading, restores scene numbers + export names onto the table by filename (no re-run) and shows the workspace. The completion card and loading overlay are now dark/branded (see `LoadingAnimation`).

Feature 32 (script alignment) makes clip selection scroll to the **matched dialogue line**, not the scene heading: `scrollScriptToClip(vm)` calls `PdfPageViewer.scrollToClip(vm)`, which jumps to the page of the clip's transcript span (falling back to the heading). This fixes "footage doesn't line up" on shooting scripts where one slugline covers many pages.

### `ui/WelcomeController.java`
Dark welcome screen (#141414). As of feature 30 it's a **two-column splash**: brand + New / Open buttons on the left, a **Recent Projects** list on the right (built from `RecentProjects.shown()`). Each recent is a clickable card; an openable one calls `MainController.loadProject(footage, script)` after launching the main window (so the user lands on a prefilled setup screen ready to Run), seeded/stale ones just open a fresh project. As of feature 31 the **Open Project** button reads a `.bintro` and calls `MainController.openProject(...)` (footage/script loaded, matches restored, lands in the workspace). Plays a fade + rise intro animation on launch. The welcome window is 760×480 (see `App.start`).

### `RecentProjects.java`
Preferences-backed list of recently-run projects (a footage folder + script pair). `record(footage, script)` is called when a run starts and when a project is saved; `shown()` returns the most-recent-first list, padded with realistic **seeded** sample entries when sparse so the splash looks full for demos. Seeded entries carry no real paths.

### `project/ProjectFile.java`
On-disk `.bintro` project: footage + script paths plus the review-table rows (`Match(filename, sceneNumber, exportName)`). Dependency-free JSON — a hand-rolled writer and a tolerant recursive-descent parser (no JSON library, consistent with `SceneMatcher`). `write(File)` / `static read(File)`; `footageFile()` / `scriptFile()` return `File` or null. Saved/opened from the File menu and the welcome screen's Open button.

### `ui/LoadingAnimation.java`
Branded loading indicator (replaces the removed `FilmReelLoader`). Plays `/media/loading.mp4` on a looping, muted ~180px `MediaView`. Same `start()`/`stop()` contract as the old loader. Works under both `mvn javafx:run` (file: URL) and packaged JARs (copies the resource to a temp file, since JavaFX Media can't read `jar:` URLs); falls back to `loading-poster.png` if media playback is unavailable. The video is white line-art baked onto `#121214`, matching the (always-dark) loading overlay for a seamless blend.

### `ui/ClipMatchViewModel.java`
JavaFX-friendly table row wrapper. Properties: `filename`, `transcript`, `sceneNumber` (editable), `sceneHeading` (auto-derived from sceneNumber), `matchType`, `exportName` (user-overridable). Has `setExportNameComputed()` (no-op if user customized) and `setExportNameByUser()` (sets customized flag).

### `ui/ScriptRenderer.java`
Renders FDX scenes as HTML with screenplay formatting (scene headings, action, character, dialogue). Used for `.fdx` files only.

### `ui/ScriptViewBridge.java`
Java object exposed to WebView JS via `window.bintro`. Has `selectClip(String filename)` called from JS gutter bar clicks.

### `ui/PdfPageViewer.java`
Extends `BorderPane`. Shows **one page at a time, scaled to fit the viewport** like macOS Preview's "fit page": top nav bar with Prev / Next buttons, a `N / total` page counter, and **zoom controls** (− / zoom % / + / Fit, feature 29). The center is a `ScrollPane` whose content is a centred `StackPane` wrapping the page; on every resize/zoom the page is sized to `fitScale × zoom` where `fitScale` fits the page into the viewport and `zoom == 1.0` is "fit". Zooming past 1.0 makes the page larger than the viewport and the ScrollPane reveals scrollbars (`MIN_ZOOM = 0.5`, `MAX_ZOOM = 4.0`, `ZOOM_STEP = 1.25`). Pages render at `RENDER_SCALE = 2.0f` for crisp downscaling and are cached; only the current page renders. Gutter clip bars (JavaFX `Rectangle` shapes) overlay the page's left edge and are positioned as **fractions of the displayed page** (Y values from `ScenePositionIndex` are PDF points, top-down), so they track the page at any zoom. `scrollToScene(n)` jumps to the page containing that scene's heading; `scrollToClip(vm)` (feature 32) jumps to the page of the clip's matched dialogue (transcript-span start), falling back to the heading. Public API (`loadPdf`, `setPositionIndex`, `updateGutterBars`, `scrollToScene`, `scrollToClip`, `setOnClipSelected`, `dispose`).

### `ui/VideoPlayerPanel.java`
JavaFX VBox with `MediaView`, play/pause button, scrub `Slider`, timecode `Label` (HH:MM:SS:FF at 24fps), volume `Slider`. Black background. Handles `MediaException` for unsupported formats (MXF, R3D, ProRes) with friendly fallback message. **Docked below the footage table** (bottom-left) in `videoSlot` inside `leftVerticalSplit`; hidden/collapsed until a clip row is selected (feature 29). As of feature 30 the controls are intuitive: click-the-video-to-toggle, spacebar play/pause, and a scrubber that seeks on click and live while dragging (a `seeking` flag suppresses playback-driven thumb updates), with current / total time read-outs either side. As of feature 31 the play/pause button uses **drawn shapes** (a `Polygon` triangle / two rounded `Rectangle` bars) swapped via `setGraphic()`, not font glyphs.

## Theming

**The app is dark-only.** Every screen renders dark for a consistent experience (the welcome splash, loading overlay, and completion card are dark regardless; the setup screen and workspace follow the theme class). The user-facing theme switcher and the Light/Navy/Forest palettes were removed — the in-app theme switching never worked reliably, and a single dark look matches the branded loader/completion.

`App.applyActiveTheme(Scene)` locks `theme-dark` onto the scene root on every navigation. `theme.css` still keeps its Light **base** rules (`.bintro-*`) with `.theme-dark .bintro-foo` descendant overrides that win because the root always carries `theme-dark`; the `.theme-navy` / `.theme-forest` blocks are dormant (no class ever applies them) and could be pruned later. There is no `ThemeManager.java`; theming lives in `App.java`.

**Do not add `@font-face` blocks to `theme.css`.** The JavaFX 17 CssParser NPEs on a `@font-face` whose URL doesn't resolve, and that aborts the ENTIRE stylesheet (this was the feature 19+20 "themes broken" bug, fixed in feature 23). Fonts are loaded in `App.loadFragmentCore()` via `Font.loadFont()` instead.

## config.properties

```properties
# Local AI backend (Msty, Ollama, or any OpenAI-compatible server)
ai.backend.url=http://localhost:11434/v1

# Model for dialogue matching
ai.match.model=qwen2.5

# Model for visual matching
ai.visual.model=gemma4

# Key frames to extract per clip for visual matching
ai.visual.frames=4

# whisper.cpp binary
whisper.binary.path=whisper/whisper

# whisper model
whisper.model.path=whisper/models/ggml-base.en.bin

# Per-clip transcription timeout in seconds (default 300). A whisper.cpp
# process that exceeds it is killed so one hung clip can't stall a run.
whisper.timeout.seconds=300
```

`config.properties` is gitignored. Copy from `config.properties.example`.

## Output Folder Format

```
output_dir/
├── Scene_01/
│   ├── 01_001.mp4
│   └── 01_002.mp4
├── Scene_03/
│   └── 03_001.mxf
├── Unmatched/
│   └── Unmatched_001.mp4
└── rename_log.csv
```

## Feature Prompt History

All features were built by pasting prompts from `prompts/` into Claude Code sessions:

| Prompt file | Feature | Status |
|---|---|---|
| feature-05-ui-maincontroller.md | Main UI + controller | Done |
| feature-06-transcript-log-script-viewer.md | Transcript log + script viewer | Done |
| feature-07-matching-fix-review-flow.md | Matching fix + review before export | Done |
| feature-08-local-fallback-matcher.md | LocalSceneMatcher offline fallback | Done |
| feature-10-script-formatting-gutter-bars.md | Script formatting + gutter bars | Done |
| feature-11-welcome-screen-menu-theming.md | Welcome screen + menu | Done |
| feature-12-script-viewer-fixes.md | Script viewer fixes | Done |
| feature-13-pdf-page-renderer.md | PDF rendered as images | Done |
| feature-14-pdf-lazy-rendering.md | Lazy PDF rendering | Done |
| feature-15-accurate-gutter-positioning.md | Pixel-accurate gutter bar positions | Done |
| feature-16-ui-redesign.md | Full UI redesign | Done |
| feature-17-msty-local-backend.md | Replace Claude API with Msty | Done |
| feature-18-smart-rename-export.md | Smart rename on export + CSV log | Done |
| feature-19-video-player.md | In-app video player | Done |
| feature-20-themes.md | Light/Dark/Navy/Forest themes | Done (bug fixed in feature 23) |
| feature-21-slate-detection.md | Slate/clapperboard detection | **NOT YET BUILT** |
| feature-22-java17-maven-port.md | Migrate to Java 17 + Maven | Done |
| feature-23-ui-overhaul.md | Theme bug fix + film-tool UI restyle | Done |
| feature-24-video-player-script-tabs.md | Resizable video player + tab/pane styling | Done |
| feature-25-transcript-drag-scrollbars.md | Transcript tab, PDF lazy-render fix, scrollbars, drag-and-drop | Done |
| feature-26-operation-health.md | Workflow smoothness: cancel/incremental runs, background scan/parse, theme coverage+persistence, export flow, robustness | Done |
| feature-27-setup-screen-floating-video-paged-pdf.md | Dedicated setup screen + full-window loading overlay, floating pop-out video player, one-page-at-a-time PDF with jump-to-scene | Done |
| feature-28-pdf-fit-to-window.md | PDF page fits the viewport (Preview-style "fit page"); gutter bars scale with the page | Done |
| feature-29-dock-video-script-zoom.md | Dock video preview below the footage table (bottom-left); add zoom in/out/fit controls to the script PDF view | Done |
| feature-30-demo-polish.md | Fullscreen, recent-projects splash (real + seeded), intuitive video controls, cinematic film-reel loader, welcome animation + shortcuts overlay, completion flourish | Done |
| feature-31-icons-nav-loader.md | Drawn play/pause icons, `.bintro` save/open + Main Menu nav, branded logo-boil loader (replaces film reel), dark branded completion card | Done |
| feature-32-script-alignment.md | Jump to matched dialogue line (not scene heading); harden transcript alignment vs shooting-script curly quotes + margin/page-number noise | Done |

## Next Feature

**Feature 21 — Slate Detection** (`prompts/feature-21-slate-detection.md`)

Reads clapperboard from the first 10 seconds of each clip using Gemma 4. Extracts scene/take/camera/roll as JSON. If detected, treated as ground truth and drives export naming (`01A_T4_CA.mp4`). Falls back gracefully if no slate found.

Classes to create: `matching/SlateData.java`, `matching/SlateDetector.java`

## Key Constraints

- **All transcription runs locally.** whisper.cpp must be bundled or set up manually. No paid transcription APIs.
- **Msty is the AI backend.** Runs locally at `http://localhost:11434/v1`. No cloud AI.
- **Java 17 + Maven only.** Run with `mvn javafx:run`. Do not add Gradle files.
- **Original files are never moved or deleted.** Only copied to the output directory.
- **Output folder format:** `Scene_01/`, `Scene_02/`, `Unmatched/` inside a user-chosen output directory.

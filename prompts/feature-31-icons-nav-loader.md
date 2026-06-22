# Feature 31 — Demo polish pass 2: icons, navigation, branded loader & completion

> Paste this whole file into a Claude Code session at the repo root. Work on the
> **`testJava17`** branch. Build/run with Maven (`mvn clean javafx:run`), never
> Gradle. Read `CLAUDE.md` first — it documents the current architecture.

This is a focused round of fixes after a demo runthrough. Four independent
items; each has its own acceptance criteria. Keep changes minimal and in the
existing style. Update `CLAUDE.md` and the feature table when done.

---

## 1. Real play / pause icons (not glyphs)

**Problem.** `VideoPlayerPanel` uses the unicode characters `▶` / `⏸`
(`PLAY_GLYPH` / `PAUSE_GLYPH`) as the button text. They render inconsistently
and look wrong.

**Do this.** Replace the glyph text with **drawn shapes** so they're crisp and
font-independent:

- **Play** = a right-pointing triangle (`javafx.scene.shape.Polygon`, 3 points,
  e.g. roughly 12×14 px).
- **Pause** = two vertical rounded bars (`javafx.scene.shape.Rectangle` ×2 with
  small arc, or an `HBox` of two bars).
- Both filled white (`#e8e8e8`), sized ~12–14 px tall.
- Put them on the existing `playPauseButton` via `setGraphic(...)` (clear the
  text). Swap the graphic in `togglePlayPause()` — keep a `playIcon` and
  `pauseIcon` node around and switch, or toggle visibility in a small
  `StackPane`.
- Keep the button visually as a compact dark rounded/circular button
  (`.video-play-button` already exists in `theme.css`; adjust if needed so a
  graphic-only button looks centered).

**Keep all existing behavior:** click-the-video-to-toggle, spacebar toggle, and
the click/drag scrubber must still work. Only the icon rendering changes.

**Acceptance:** the button shows a clean triangle when paused and two bars when
playing; no text characters; toggling swaps them correctly.

---

## 2. Project navigation + Save Project

**Problem.** Once in the main window there's no way to (a) get back to the
welcome screen, or (b) save / keep a project to reopen later. The `File → Save
Project` menu item is currently `disable="true"`, and `Open Project…` is a stub
in both `WelcomeController.onOpenProject()` and
`MainController.onMenuOpenProject()`.

### 2a. Back to Main Menu (required)
- Add **`File → Main Menu`** (suggested accelerator `Shortcut+M`) in
  `MainView.fxml` → handler `onBackToMainMenu()` in `MainController`.
- It opens a fresh welcome window (load `/fxml/WelcomeView.fxml` in a new
  `Stage`, sized 760×480 like `App.start`, theme applied) and closes the current
  main window. Mirror the scene/stage setup already in
  `WelcomeController.openMain(...)` / `App.start(...)`.
- Guard against losing an in-flight run: if `analysisTask` is running, ignore
  (or cancel) — match the existing `onShowSetup()` guard.

### 2b. Save / Open a project file (required)
Define a tiny on-disk project format so multiple projects can be kept and
reopened, and so the recents list reflects real saved work.

- **Format:** a `.bintro` JSON file. Keep it dependency-free — hand-write/parse
  with a small helper (no new libraries), or a minimal manual JSON writer/reader
  in a new `com.bintro.project.ProjectFile` class. Schema:

  ```json
  {
    "version": 1,
    "name": "Neon Alley — Reel 2",
    "footage": "/abs/path/to/footage",
    "script": "/abs/path/to/script.pdf",
    "matches": [
      { "filename": "A001.mov", "sceneNumber": 3, "exportName": "03_001" }
    ]
  }
  ```

- **Save Project** (`File → Save Project`, enable the existing item; accelerator
  `Shortcut+S`): prompt with a `FileChooser` (save dialog, `*.bintro`), write the
  current footage/script paths and the review-table rows
  (`clipTable.getItems()` → filename, `sceneNumber()`, export name). Then call
  `RecentProjects.record(footage, script)` so it shows on the splash. Disable the
  item until a footage+script are loaded (same readiness rule as Run).
- **Open Project** (`File → Open Project…` and the welcome screen's *Open
  Project* button — replace both stubs): read a `.bintro`, open/populate the
  main window via `loadProject(...)`, then **restore the saved matches** onto the
  table rows without re-running analysis (match by filename; set scene number +
  export name). If the saved paths no longer exist, show a friendly status
  message instead of failing.
- Optionally extend `RecentProjects.Entry` to remember the `.bintro` path so a
  recent card can reopen the saved file (with restored matches) rather than just
  re-prefilling the setup screen. Nice-to-have, not required.

**Acceptance:** I can Save a project to a `.bintro`, return to the main menu,
Open that `.bintro`, and land in the workspace with my footage/script loaded and
my scene assignments restored — no re-run needed.

---

## 3. Branded loading animation (replaces the film reel)

**Problem.** The current `FilmReelLoader` (rotating reel) "isn't doing it." A
replacement animation has been provided and committed.

**Assets (already in the repo):**
- `src/main/resources/media/loading.mp4` — the Bintro logo mark with a hand-drawn
  "boil" animation. White line-art **baked onto a dark background `#121214`**,
  480×480, H.264, ~10 s, silent. (Source was ProRes 4444 with alpha; JavaFX can't
  play ProRes or alpha video, hence the baked H.264.)
- `src/main/resources/media/loading-poster.png` — a representative still, same
  dark bg, for a fallback.

**Do this.**
- Create `com.bintro.ui.LoadingAnimation` (a `StackPane` or `Region`) that plays
  `loading.mp4` on a `MediaView`, looping (`MediaPlayer.setCycleCount(INDEFINITE)`,
  `setMute(true)`), sized ~160–200 px square. Expose `start()` / `stop()` that
  play/pause and show/hide (mirror `FilmReelLoader`'s API so the swap is small).
- In `MainController`: replace the `FilmReelLoader filmReel` field + its
  injection in `initialize()` and the start/stop in `setLoadingOverlayShown(...)`
  with `LoadingAnimation`. Delete `FilmReelLoader.java` once unused.
- **The loading overlay must be dark in every theme**, because the art is
  white-on-dark. In `theme.css`, make `.bintro-loading-overlay` a fixed dark
  background **`#121214`** (matching the baked video) for the base rule, and
  **remove/override the per-theme `.theme-* .bintro-loading-overlay` tints** so
  Light/Dark/Navy/Forest all use the same dark overlay. Make the overlay's title
  + status text light (`#f0f0f0` / `#aaaaaa`) for all themes too. Because the
  video square is the same `#121214`, it should blend seamlessly into the
  overlay — verify there's no visible seam.

**JavaFX Media gotchas (important):**
- `javafx.scene.media.Media` **cannot load from inside a JAR** (`jar:` URLs
  fail). Under `mvn javafx:run` the resource resolves to a `file:` URL and works.
  For packaged/fat-jar builds, detect a non-`file` URL and copy the resource to a
  temp file (`Files.createTempFile`, `deleteOnExit`) and play from that. Implement
  this so it works in both modes.
- Wrap `Media`/`MediaPlayer` construction in try/catch; on failure show the
  `loading-poster.png` in an `ImageView` instead (graceful fallback). The app
  must never hang or crash if media playback is unavailable.

**Acceptance:** starting a run shows the looping Bintro logo animation centered
on a seamless dark overlay in all four themes; it stops cleanly when the overlay
hides; failure falls back to the poster image.

---

## 4. Completion state (replace the current flourish)

**Problem.** The completion flourish (green disc + drawn check via
`showCompletionFlourish(...)` in `MainController`) "isn't doing it" and clashes
with the new dark, branded look.

**Do this.** Redesign the success moment to be cohesive with the dark loader:
- Use the **same dark `#121214` overlay** treatment, not a translucent scrim over
  the themed workspace.
- Show the **Bintro logo mark** (reuse `loading-poster.png` in an `ImageView`, or
  the settled final look of the animation) as the hero, with a brief
  scale + fade-in.
- Below it: a clean **"Done"** headline and the summary line
  **"N clips matched across M scenes"** (the counts are already computed in
  `finishRun`'s success branch). White text.
- Add one tasteful accent — e.g. a thin gold (`#c8a830`) underline or a small
  gold check that draws in — but keep it minimal and on-brand. No large green
  disc.
- Hold ~1.2–1.5 s, then fade out to reveal the workspace (keep the existing
  timing structure / `SequentialTransition`).
- Update the `.bintro-flourish-*` rules in `theme.css` accordingly (dark bg,
  light text, gold accent), theme-independent.

**Acceptance:** on a successful run, a dark, on-brand completion card appears
(logo + "Done" + count summary + subtle gold accent), holds briefly, and fades
into the workspace. Consistent look with the new loader across all themes.

---

## Wrap-up
- Build clean: `mvn clean javafx:run`. Test each theme (⌘1–⌘4), a run end-to-end,
  Save → Main Menu → Open, and the video play/pause + scrubber.
- Update `CLAUDE.md`: new files (`LoadingAnimation`, `ProjectFile`), removal of
  `FilmReelLoader`, the new File-menu items, and add a feature-31 row to the
  history table.
- Keep commits focused; the four items can be separate commits.

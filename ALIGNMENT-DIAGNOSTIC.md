# Script-alignment diagnostic

A troubleshooting harness for the "gutter bars don't line up" problem. It runs a
script through the **same** chain the app uses
(`ScriptParser.parse` → `ScenePositionIndex.buildWithReport`) and reports, per
scene, exactly which stage failed — instead of silently falling back to the
uniform per-page estimate the way the live UI does.

## Why bars misalign

Alignment depends on several per-script assumptions. Each failure is silent in
the app (it falls back), so the diagnostic exists to make them visible:

1. **Two extraction passes must agree.** Scenes are parsed with a plain
   `PDFTextStripper` (`ScriptParser`), but gutter positions come from a
   *position-sorted* `PositionAwareTextStripper` (`ScenePositionIndex`). The two
   are reconciled by an **exact** normalised-string match on heading text. Any
   whitespace/punctuation/wrapping difference drops that scene to the fallback.
2. **The slugline regex** only matches `INT./EXT.` forms. Headings it misses
   change the scene count and desync the ordered reconciliation.
3. **Line-grouping tolerance** (`2.0pt`) assumes a leading; unusual spacing
   merges or splits lines and shifts every Y after it.
4. **Transcript span** needs ≥30% of a clip's transcript words to appear, in
   order, in the scene body. Noisy/ad-libbed audio drops below that and the bar
   spans the whole scene.

## Run it

```bash
mvn -q exec:java \
  -Dexec.mainClass=com.bintro.diag.AlignmentDiagnostic \
  -Dexec.args="/path/to/script.pdf"
```

Add a transcripts CSV to also check stage 4 (does each clip localise inside its
scene):

```bash
mvn -q exec:java \
  -Dexec.mainClass=com.bintro.diag.AlignmentDiagnostic \
  -Dexec.args="/path/to/script.pdf /path/to/transcripts.csv"
```

The CSV is one row per clip — `clip,scene,transcript` — where `scene` is the
scene number the matcher assigned the clip:

```
clip,scene,transcript
A001_C003.mov,3,coffee please took you long enough
A001_C004.mov,3,"took you long enough, let's go"
```

Everything after the second comma is the transcript, so unquoted commas are
fine. A copy of the report is written to `bintro-alignment-report.md`.

## Reading the report

- **Stage 1** — parsed scene count.
- **Stage 2** — detected sluglines, how many scenes positioned vs fell back,
  and for each fallback the **closest detected slugline** (the near-miss whose
  difference broke the exact match — this is the actionable clue).
- **Stage 3** — per clip: aligned, fell back to whole-scene (with the match
  ratio), or scene-not-positioned.

A healthy script shows parsed-scene count == detected-slugline count and 0
fallbacks. When a script "only works for one example," compare a working and a
failing report side by side — the divergence (regex misses, heading near-misses,
or low transcript ratios) points straight at the stage to fix.

## The root-cause fix worth considering

The single biggest fragility is the two-extractor reconciliation in stage 2.
Deriving both the parsed scenes and their positions from **one**
position-aware pass removes the exact-match step entirely, so headings can't
"fail to reconcile." That's the structural change to make once the diagnostic
confirms which scripts break and why.

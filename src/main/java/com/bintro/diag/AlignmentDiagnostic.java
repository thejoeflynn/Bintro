package com.bintro.diag;

import com.bintro.parser.Scene;
import com.bintro.parser.ScenePositionIndex;
import com.bintro.parser.ScenePositionIndex.BuildReport;
import com.bintro.parser.ScenePositionIndex.ScenePosition;
import com.bintro.parser.ScenePositionIndex.SkippedScene;
import com.bintro.parser.ScenePositionIndex.SpanResult;
import com.bintro.parser.ScriptParser;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Standalone troubleshooting harness for the script-alignment chain.
 *
 * <p>The production pipeline silently falls back to a uniform per-page estimate
 * whenever any stage of alignment fails, which makes "the gutter bars don't line
 * up" hard to debug: you can't see <em>which</em> stage broke for a given script.
 * This tool runs a script PDF through the exact same chain
 * ({@link ScriptParser#parse} → {@link ScenePositionIndex#buildWithReport}) and
 * prints a per-scene report of what positioned, what fell back, and — crucially —
 * the near-miss detected slugline that broke each failed exact-match.
 *
 * <h2>Usage</h2>
 * <pre>
 *   mvn -q exec:java \
 *     -Dexec.mainClass=com.bintro.diag.AlignmentDiagnostic \
 *     -Dexec.args="/path/to/script.pdf [/path/to/transcripts.csv]"
 * </pre>
 *
 * <p>The optional transcripts CSV exercises the transcript-span stage that
 * positions a clip's bar <em>within</em> its scene. One row per clip:
 * <pre>
 *   clip,scene,transcript
 *   A001_C003.mov,3,"coffee please took you long enough"
 * </pre>
 * The {@code scene} column is the scene number the matcher assigned the clip.
 * Quotes around the transcript are optional; everything after the second comma
 * is treated as the transcript (so unquoted commas in dialogue are fine).
 *
 * <p>A copy of the report is written to {@code bintro-alignment-report.md} in the
 * working directory.
 */
public final class AlignmentDiagnostic {

    private AlignmentDiagnostic() {
    }

    public static void main(String[] args) {
        // No System.exit() anywhere: under `mvn exec:java` the main runs in the
        // same JVM and exit calls surface as an opaque
        // "An exception occurred while executing the Java class". We print and
        // return instead, and catch Throwable so an Error (e.g. a PDFBox API
        // mismatch) is shown plainly rather than wrapped by Maven.
        if (args.length < 1) {
            System.err.println("Usage: AlignmentDiagnostic <script.pdf|.fdx> "
                + "[transcripts.csv]");
            return;
        }

        File scriptFile = new File(args[0]);
        File transcriptsCsv = args.length >= 2 ? new File(args[1]) : null;

        if (!scriptFile.isFile()) {
            System.err.println("Script not found: " + scriptFile.getAbsolutePath());
            return;
        }

        StringBuilder md = new StringBuilder();
        try {
            run(scriptFile, transcriptsCsv, md);
        } catch (Throwable t) {
            System.err.println();
            System.err.println("Diagnostic failed: " + t);
            t.printStackTrace();
            return;
        }

        Path out = Path.of("bintro-alignment-report.md").toAbsolutePath();
        try {
            Files.write(out, md.toString().getBytes(StandardCharsets.UTF_8));
            System.out.println();
            System.out.println("Markdown report written to: " + out);
        } catch (IOException e) {
            System.err.println("Could not write report file: " + e);
        }
    }

    private static void run(File scriptFile, File transcriptsCsv, StringBuilder md)
            throws IOException {
        String name = scriptFile.getName();
        emit(md, "# Bintro alignment diagnostic");
        emit(md, "");
        emit(md, "Script: `" + scriptFile.getAbsolutePath() + "`");
        emit(md, "");

        // ── Stage 1: parse scenes (plain PDFTextStripper path) ──
        List<Scene> scenes = new ScriptParser().parse(scriptFile);
        emit(md, "## Stage 1 — ScriptParser.parse");
        emit(md, "");
        emit(md, "Parsed scenes: **" + scenes.size() + "**");
        emit(md, "");

        boolean isPdf = name.toLowerCase().endsWith(".pdf");
        if (!isPdf) {
            emit(md, "> Position indexing is PDF-only — `" + name + "` is not a PDF, "
                + "so the gutter-bar alignment stages below are skipped. The scene "
                + "list above is still useful for checking detection.");
            emit(md, "");
            listScenes(md, scenes);
            return;
        }

        // ── Stage 2: position-aware extraction + reconciliation ──
        BuildReport report = ScenePositionIndex.buildWithReport(scriptFile, scenes);
        ScenePositionIndex index = report.index();

        int positioned = scenes.size() - report.skipped().size();
        emit(md, "## Stage 2 — ScenePositionIndex (position-aware extraction)");
        emit(md, "");
        emit(md, "Grouped text lines: **" + report.totalLines() + "**");
        emit(md, "Detected sluglines: **" + report.detectedSluglineCount() + "**");
        emit(md, "Scenes positioned: **" + positioned + " / " + scenes.size() + "**");
        if (!report.skipped().isEmpty()) {
            emit(md, "Scenes that **fell back** to the uniform heuristic: **"
                + report.skipped().size() + "**");
        }
        emit(md, "");

        if (scenes.size() != report.detectedSluglineCount()) {
            emit(md, "> ⚠️ Parsed-scene count (" + scenes.size() + ") differs from "
                + "detected-slugline count (" + report.detectedSluglineCount()
                + "). The two extraction passes disagree on how many scenes exist — "
                + "a classic source of drift. Compare the slugline regex against the "
                + "headings this script actually uses.");
            emit(md, "");
        }

        // Per-scene table.
        emit(md, "### Per-scene positioning");
        emit(md, "");
        emit(md, "| Scene | Parsed heading | Positioned? | Page | Body lines |");
        emit(md, "|------:|----------------|:-----------:|-----:|-----------:|");
        for (Scene scene : scenes) {
            ScenePosition pos = index.get(scene.sceneNumber());
            if (pos != null) {
                emit(md, "| " + scene.sceneNumber() + " | "
                    + cell(scene.heading()) + " | ✓ | "
                    + (pos.headingPage() + 1) + " | " + pos.lines().size() + " |");
            } else {
                emit(md, "| " + scene.sceneNumber() + " | "
                    + cell(scene.heading()) + " | ✗ | — | — |");
            }
        }
        emit(md, "");

        // Detail on each fallback — the near-miss is the actionable clue.
        if (!report.skipped().isEmpty()) {
            emit(md, "### Why scenes fell back (exact-match near-misses)");
            emit(md, "");
            emit(md, "Each parsed heading must match a detected slugline **exactly** "
                + "(after normalising case/whitespace/quotes). When it doesn't, the "
                + "closest detected slugline is shown — the difference is what broke "
                + "the match.");
            emit(md, "");
            for (SkippedScene s : report.skipped()) {
                emit(md, "- **Scene " + s.sceneNumber() + "**");
                emit(md, "  - parsed:   `" + safe(s.parsedHeading()) + "`");
                emit(md, "  - closest:  `" + safe(s.closestDetected()) + "`");
            }
            emit(md, "");
        }

        // ── Stage 3: transcript span (optional) ──
        if (transcriptsCsv != null) {
            stage3Transcripts(md, transcriptsCsv, index);
        } else {
            emit(md, "## Stage 3 — transcript span");
            emit(md, "");
            emit(md, "_No transcripts CSV supplied; skipped. Pass one as the second "
                + "argument to check that each clip's dialogue localises within its "
                + "matched scene._");
            emit(md, "");
        }

        // Console summary already streamed via emit(); add a closing line.
        System.out.println();
        System.out.println("SUMMARY: " + positioned + "/" + scenes.size()
            + " scenes positioned, " + report.skipped().size() + " fell back.");
    }

    private static void stage3Transcripts(StringBuilder md, File csv,
                                          ScenePositionIndex index) throws IOException {
        emit(md, "## Stage 3 — transcript span (per clip)");
        emit(md, "");
        List<String[]> rows = readTranscriptCsv(csv);
        if (rows.isEmpty()) {
            emit(md, "_No usable rows in " + csv.getName() + "._");
            emit(md, "");
            return;
        }
        for (String[] row : rows) {
            String clip = row[0];
            int sceneNum;
            try {
                sceneNum = Integer.parseInt(row[1].trim());
            } catch (NumberFormatException e) {
                emit(md, "- **" + safe(clip) + "** — ⚠ bad scene number `"
                    + safe(row[1]) + "`");
                continue;
            }
            String transcript = row[2];
            SpanResult r = index.findTranscriptSpanVerbose(sceneNum, transcript);
            emit(md, "- **" + safe(clip) + "** (scene " + sceneNum + ")");
            if (r == null) {
                emit(md, "  - ✗ scene not positioned (no index entry)");
            } else if (r.matched()) {
                emit(md, "  - ✓ aligned, pages " + ((int) r.span()[0] + 1) + "–"
                    + ((int) r.span()[2] + 1) + " — matched " + r.matchedWords()
                    + "/" + r.totalWords() + " words (" + pct(r.ratio()) + ")");
                emit(md, "  - span starts at: `" + safe(r.firstLineText()) + "`");
                emit(md, "  - span ends at:   `" + safe(r.lastLineText()) + "`");
            } else {
                emit(md, "  - ⚠ fell back to whole scene — matched only "
                    + r.matchedWords() + "/" + r.totalWords() + " words ("
                    + pct(r.ratio()) + ", below 30% threshold)");
                if (r.firstLineText() != null) {
                    emit(md, "  - nearest anchor would have been: `"
                        + safe(r.firstLineText()) + "`");
                }
            }
        }
        emit(md, "");
        emit(md, "_\"Span starts at\" is the script line the bar's top is pinned to. "
            + "If that's an action/description line above the dialogue, the start is "
            + "anchoring early (cause 2). \"Fell back\" means the bar spans the whole "
            + "scene from the heading (cause 1)._");
        emit(md, "");
    }

    /**
     * Reads {@code clip,scene,transcript} rows. Splits on the first two commas
     * only, so unquoted commas inside the transcript are preserved. Skips blank
     * lines, {@code #} comments, and a leading header row beginning with "clip".
     * Surrounding quotes on the transcript field are stripped.
     */
    private static List<String[]> readTranscriptCsv(File csv) throws IOException {
        List<String[]> rows = new ArrayList<>();
        List<String> lines = Files.readAllLines(csv.toPath(), StandardCharsets.UTF_8);
        boolean first = true;
        for (String raw : lines) {
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            if (first) {
                first = false;
                if (line.toLowerCase().startsWith("clip,")) {
                    continue; // header
                }
            }
            int c1 = line.indexOf(',');
            int c2 = c1 < 0 ? -1 : line.indexOf(',', c1 + 1);
            if (c1 < 0 || c2 < 0) {
                continue; // malformed
            }
            String clip = line.substring(0, c1).strip();
            String scene = line.substring(c1 + 1, c2).strip();
            String transcript = stripQuotes(line.substring(c2 + 1).strip());
            rows.add(new String[]{clip, scene, transcript});
        }
        return rows;
    }

    private static void listScenes(StringBuilder md, List<Scene> scenes) {
        emit(md, "| Scene | Heading |");
        emit(md, "|------:|---------|");
        for (Scene s : scenes) {
            emit(md, "| " + s.sceneNumber() + " | " + cell(s.heading()) + " |");
        }
        emit(md, "");
    }

    private static String stripQuotes(String s) {
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            return s.substring(1, s.length() - 1);
        }
        return s;
    }

    /** Emits a line to both the console and the markdown buffer. */
    private static void emit(StringBuilder md, String line) {
        System.out.println(line);
        md.append(line).append('\n');
    }

    /** Escapes a value for use inside a markdown table cell. */
    private static String cell(String s) {
        return safe(s).replace("|", "\\|");
    }

    private static String safe(String s) {
        return s == null ? "(none)" : s;
    }

    private static String pct(double ratio) {
        return Math.round(ratio * 100) + "%";
    }
}

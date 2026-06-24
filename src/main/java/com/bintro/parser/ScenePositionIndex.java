package com.bintro.parser;

import com.bintro.parser.PositionAwareTextStripper.TextChunk;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Pixel-accurate position lookup for screenplay scenes. Walks a PDF with
 * {@link PositionAwareTextStripper} to record each scene heading's page +
 * Y coordinate (PDF user-space points, top-down) and the position of every
 * line that follows the heading until the next one.
 *
 * <p>After Phase-1 matching completes, {@link #findTranscriptSpan} runs a
 * subsequence match of the clip's transcript against the scene's lines to
 * return the exact {@code [startPage, startY, endPage, endY]} the clip
 * covers. The viewer translates those points into pixel offsets on the
 * rendered page images and draws gutter-bar segments that align with the
 * actual dialogue rather than a uniform-distribution estimate.
 */
public class ScenePositionIndex {

    /**
     * Local copy of the slugline regex from {@link ScriptParser}. The
     * constraint not to modify {@code ScriptParser} forbids exposing the
     * pattern there, so we mirror it here. Any change to the canonical
     * pattern needs to be reflected in both places.
     */
    private static final Pattern SLUGLINE = Pattern.compile(
        "^\\s*(?:\\d+[A-Za-z]?\\s+)?" +
        "(?:INT\\.?/EXT\\.?|EXT\\.?/INT\\.?|I/E\\.?|INT\\.?|EXT\\.?)\\s+\\S.*$",
        Pattern.CASE_INSENSITIVE
    );

    /** Two chunks within this many PDF points on the same page count as
     *  belonging to the same logical line. */
    private static final float LINE_GROUPING_TOL_PT = 2.0f;

    /** Below this fraction of transcript words aligned, the span is rejected. */
    private static final double TRANSCRIPT_MATCH_MIN_RATIO = 0.3;

    public record LinePosition(String text, int page, float y) {
    }

    public record ScenePosition(int sceneNumber,
                                int headingPage,
                                float headingY,
                                List<LinePosition> lines) {
    }

    /**
     * A parsed scene that could not be aligned to a slugline in the
     * position-aware extraction (so it falls back to the uniform heuristic).
     * {@code closestDetected} is the detected slugline with the highest
     * token-overlap to the parsed heading — usually the line that <em>should</em>
     * have matched but differs by whitespace/punctuation/wrapping, which is the
     * single most useful clue for diagnosing why alignment failed.
     */
    public record SkippedScene(int sceneNumber,
                               String parsedHeading,
                               String closestDetected) {
    }

    /**
     * Diagnostic result of {@link #buildWithReport}: the built index plus the
     * raw counts and the list of scenes that failed to position. Lets a
     * troubleshooting harness see exactly where the script-side chain breaks
     * instead of silently falling back.
     */
    public record BuildReport(ScenePositionIndex index,
                              int totalLines,
                              int detectedSluglineCount,
                              List<String> detectedSluglines,
                              List<SkippedScene> skipped) {
    }

    /**
     * Verbose result of a transcript-span lookup. {@code matched} is whether the
     * span cleared {@link #TRANSCRIPT_MATCH_MIN_RATIO}; {@code span} is non-null
     * only then. Lets the diagnostic distinguish "scene not positioned"
     * ({@code null} result) from "transcript didn't align" ({@code matched=false}).
     */
    public record SpanResult(boolean matched,
                             int matchedWords,
                             int totalWords,
                             double ratio,
                             float[] span,
                             String firstLineText,
                             String lastLineText) {
    }

    private final Map<Integer, ScenePosition> index = new LinkedHashMap<>();

    /**
     * Builds the index by running a {@link PositionAwareTextStripper} over
     * the PDF and matching detected scene headings to the supplied parsed
     * {@code scenes} list (by normalised heading text).
     */
    public static ScenePositionIndex build(File pdfFile, List<Scene> scenes)
            throws IOException {
        return buildWithReport(pdfFile, scenes).index();
    }

    /**
     * Same as {@link #build} but additionally returns a {@link BuildReport}
     * describing what was detected and which parsed scenes failed to align.
     * The production path calls {@link #build}; this overload exists so the
     * alignment diagnostic can see inside the (otherwise silent) reconciliation
     * step without duplicating its logic.
     */
    public static BuildReport buildWithReport(File pdfFile, List<Scene> scenes)
            throws IOException {
        if (scenes == null) {
            scenes = List.of();
        }
        ScenePositionIndex result = new ScenePositionIndex();

        List<TextChunk> chunks;
        try (PDDocument doc = Loader.loadPDF(pdfFile)) {
            PositionAwareTextStripper stripper = new PositionAwareTextStripper();
            chunks = stripper.extract(doc);
        }
        List<LinePosition> lines = groupChunksIntoLines(chunks);

        // Walk lines, demarcating scene blocks at each slugline. Lines between
        // one slugline and the next belong to that scene.
        List<LinePosition> detectedHeadings = new ArrayList<>();
        List<List<LinePosition>> detectedBodies = new ArrayList<>();
        List<LinePosition> currentBody = null;

        for (LinePosition line : lines) {
            if (SLUGLINE.matcher(line.text()).matches()) {
                detectedHeadings.add(line);
                currentBody = new ArrayList<>();
                detectedBodies.add(currentBody);
            } else if (currentBody != null && !isNoiseLine(line.text())) {
                // Skip standalone margin scene-numbers / page-numbers so they
                // don't pollute the body lines used for transcript alignment.
                currentBody.add(line);
            }
        }

        // Reconcile parsed scenes to detected sluglines. Both lists are in
        // document order, so when their counts agree we pair them positionally;
        // only when they diverge do we fall back to fragile text-matching.
        List<SkippedScene> skipped = new ArrayList<>();
        if (!scenes.isEmpty() && detectedHeadings.size() == scenes.size()) {
            // Counts agree → pair the k-th parsed scene with the k-th detected
            // slugline directly. This is robust against headings whose extracted
            // *text* differs between the two passes — notably shooting scripts
            // that print scene numbers in both margins, where the position-sorted
            // pass yields "149 INT. ... 149" but the plain pass fuses the margin
            // number onto the heading ("INT. ...149 149"). Exact text-matching
            // rejected every such scene (0/N positioned); positional pairing
            // aligns them correctly without disturbing clean spec scripts.
            for (int i = 0; i < scenes.size(); i++) {
                Scene scene = scenes.get(i);
                LinePosition heading = detectedHeadings.get(i);
                List<LinePosition> body = detectedBodies.get(i);
                result.index.put(scene.sceneNumber(),
                    new ScenePosition(scene.sceneNumber(),
                        heading.page(), heading.y(), List.copyOf(body)));
            }
        } else {
            // Counts disagree → positional pairing could silently misalign, so
            // match each parsed heading to a detected slugline by normalised
            // text, walking both lists in order and skipping mismatches
            // gracefully (those scenes fall back to the uniform heuristic).
            int detectedCursor = 0;
            for (Scene scene : scenes) {
                String want = normalise(scene.heading());
                int matchedAt = -1;
                for (int j = detectedCursor; j < detectedHeadings.size(); j++) {
                    if (normalise(detectedHeadings.get(j).text()).equals(want)) {
                        matchedAt = j;
                        break;
                    }
                }
                if (matchedAt < 0) {
                    skipped.add(new SkippedScene(scene.sceneNumber(), scene.heading(),
                        closestDetected(scene.heading(), detectedHeadings)));
                    continue;
                }
                LinePosition heading = detectedHeadings.get(matchedAt);
                List<LinePosition> body = detectedBodies.get(matchedAt);
                result.index.put(scene.sceneNumber(),
                    new ScenePosition(scene.sceneNumber(),
                        heading.page(), heading.y(), List.copyOf(body)));
                detectedCursor = matchedAt + 1;
            }
        }

        List<String> detectedTexts = new ArrayList<>(detectedHeadings.size());
        for (LinePosition h : detectedHeadings) {
            detectedTexts.add(h.text());
        }
        return new BuildReport(result, lines.size(), detectedHeadings.size(),
            List.copyOf(detectedTexts), List.copyOf(skipped));
    }

    /**
     * Returns the detected slugline with the highest token-overlap (Jaccard) to
     * {@code parsedHeading}, or {@code null} if none were detected. Used only by
     * the diagnostic to surface the near-miss that broke exact-match alignment.
     */
    private static String closestDetected(String parsedHeading,
                                          List<LinePosition> detected) {
        Set<String> wantTokens = new HashSet<>(
            Arrays.asList(normalise(parsedHeading).split(" ")));
        String best = null;
        double bestScore = -1;
        for (LinePosition h : detected) {
            Set<String> candTokens = new HashSet<>(
                Arrays.asList(normalise(h.text()).split(" ")));
            Set<String> inter = new HashSet<>(wantTokens);
            inter.retainAll(candTokens);
            int union = wantTokens.size() + candTokens.size() - inter.size();
            double score = union == 0 ? 0.0 : (double) inter.size() / union;
            if (score > bestScore) {
                bestScore = score;
                best = h.text();
            }
        }
        return best;
    }

    /** Returns the indexed position for {@code sceneNumber}, or {@code null}. */
    public ScenePosition get(int sceneNumber) {
        return index.get(sceneNumber);
    }

    /**
     * Subsequence-matches {@code transcript}'s words against the scene's
     * lines. Returns the spanning rectangle as
     * {@code [startPage, startY, endPage, endY]} in PDF points, or
     * {@code null} if fewer than 30 % of transcript words align.
     */
    public float[] findTranscriptSpan(int sceneNumber, String transcript) {
        SpanResult r = findTranscriptSpanVerbose(sceneNumber, transcript);
        return r == null ? null : r.span();
    }

    /**
     * Same subsequence match as {@link #findTranscriptSpan} but reports the
     * matched-word count and ratio even when the span is rejected, so the
     * diagnostic can tell a near-miss (e.g. ratio 0.28) from a total miss.
     * Returns {@code null} only when the scene has no indexed position or the
     * transcript is empty.
     */
    public SpanResult findTranscriptSpanVerbose(int sceneNumber, String transcript) {
        ScenePosition pos = index.get(sceneNumber);
        if (pos == null || pos.lines().isEmpty()
            || transcript == null || transcript.isBlank()) {
            return null;
        }

        List<String> transcriptWords = tokenize(transcript);
        if (transcriptWords.isEmpty()) {
            return null;
        }

        // Build a flat (word, lineIdx) stream over the scene's lines.
        List<String> sceneWords = new ArrayList<>();
        List<Integer> sceneLineIdx = new ArrayList<>();
        List<LinePosition> lines = pos.lines();
        for (int li = 0; li < lines.size(); li++) {
            for (String w : tokenize(lines.get(li).text())) {
                sceneWords.add(w);
                sceneLineIdx.add(li);
            }
        }
        if (sceneWords.isEmpty()) {
            return null;
        }

        int cursor = 0;
        int matched = 0;
        int firstLine = -1;
        int lastLine = -1;
        for (String tw : transcriptWords) {
            for (int j = cursor; j < sceneWords.size(); j++) {
                if (sceneWords.get(j).equals(tw)) {
                    int li = sceneLineIdx.get(j);
                    if (firstLine < 0) {
                        firstLine = li;
                    }
                    lastLine = li;
                    cursor = j + 1;
                    matched++;
                    break;
                }
            }
        }

        double ratio = (double) matched / transcriptWords.size();
        boolean ok = firstLine >= 0
            && matched >= transcriptWords.size() * TRANSCRIPT_MATCH_MIN_RATIO;
        float[] span = null;
        if (ok) {
            LinePosition first = lines.get(firstLine);
            LinePosition last = lines.get(lastLine);
            span = new float[]{first.page(), first.y(), last.page(), last.y()};
        }
        // Surface the lines the span anchors to (even on a near-miss) so the
        // diagnostic can show whether the start latched onto an action line
        // above the real dialogue.
        String firstText = firstLine >= 0 ? lines.get(firstLine).text() : null;
        String lastText = lastLine >= 0 ? lines.get(lastLine).text() : null;
        return new SpanResult(ok, matched, transcriptWords.size(), ratio, span,
            firstText, lastText);
    }

    /**
     * Coalesces chunks emitted at the same Y on the same page into a single
     * {@link LinePosition} whose text is the chunks joined with spaces.
     */
    private static List<LinePosition> groupChunksIntoLines(List<TextChunk> chunks) {
        List<LinePosition> lines = new ArrayList<>();
        int curPage = -1;
        float curY = Float.NaN;
        StringBuilder curText = new StringBuilder();

        for (TextChunk chunk : chunks) {
            boolean sameLine = chunk.page() == curPage
                && !Float.isNaN(curY)
                && Math.abs(chunk.y() - curY) < LINE_GROUPING_TOL_PT;
            if (sameLine) {
                if (curText.length() > 0) {
                    curText.append(' ');
                }
                curText.append(chunk.text());
            } else {
                if (curText.length() > 0) {
                    lines.add(new LinePosition(curText.toString().strip(), curPage, curY));
                }
                curPage = chunk.page();
                curY = chunk.y();
                curText.setLength(0);
                curText.append(chunk.text());
            }
        }
        if (curText.length() > 0) {
            lines.add(new LinePosition(curText.toString().strip(), curPage, curY));
        }
        return lines;
    }

    private static String normalise(String s) {
        if (s == null) {
            return "";
        }
        return canonicalize(s).toLowerCase().replaceAll("\\s+", " ").strip();
    }

    private static List<String> tokenize(String text) {
        List<String> words = new ArrayList<>();
        if (text == null) {
            return words;
        }
        String t = canonicalize(text);
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (Character.isLetter(c) || Character.isDigit(c) || c == '\'') {
                cur.append(Character.toLowerCase(c));
            } else if (cur.length() > 0) {
                words.add(cur.toString());
                cur.setLength(0);
            }
        }
        if (cur.length() > 0) {
            words.add(cur.toString());
        }
        return words;
    }

    /**
     * Folds typographic punctuation to ASCII so a transcript (which whisper
     * emits with straight quotes) aligns with a script that uses curly quotes:
     * {@code ’‘‛ʼ → '}, {@code “”„ → "}, en/em dashes → {@code -}. Without this,
     * a word like "I'm" tokenizes differently on each side and the transcript
     * span match fails, dropping the gutter bar back to the whole-scene extent.
     */
    private static String canonicalize(String s) {
        if (s == null) {
            return "";
        }
        return s
            .replace('’', '\'').replace('‘', '\'')
            .replace('‛', '\'').replace('ʼ', '\'')
            .replace('“', '"').replace('”', '"').replace('„', '"')
            .replace('–', '-').replace('—', '-');
    }

    /**
     * True for a line that is just a margin scene-number or a page-number
     * (e.g. {@code "20"}, {@code "12A"}, {@code "25."}). Shooting scripts print
     * these in the margins and they end up as standalone extracted lines; they
     * must not be treated as dialogue/action when aligning a transcript.
     */
    private static boolean isNoiseLine(String text) {
        if (text == null) {
            return false;
        }
        String t = text.strip();
        return t.matches("\\d{1,4}[A-Za-z]?\\.?");
    }
}

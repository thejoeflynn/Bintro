package com.bintro.diag;

import com.bintro.parser.Scene;
import com.bintro.parser.ScenePositionIndex;
import com.bintro.parser.ScenePositionIndex.BuildReport;
import com.bintro.parser.ScenePositionIndex.SpanResult;
import com.bintro.parser.ScriptParser;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies the diagnostic plumbing added to {@link ScenePositionIndex}
 * (buildWithReport / findTranscriptSpanVerbose / closest-detected) against a
 * synthetic single-page screenplay PDF generated in-memory, so the test needs
 * no external fixtures.
 */
class AlignmentDiagnosticTest {

    private static final String[] SCREENPLAY_LINES = {
        "INT. KITCHEN - DAY",
        "Alice cracks an egg into a bowl.",
        "ALICE",
        "Coffee please.",
        "BOB",
        "Took you long enough.",
        "EXT. PARKING LOT - NIGHT",
        "Bob waits by his car in the cold.",
    };

    @Test
    void reportPositionsBothScenesAndAlignsTranscript() throws IOException {
        File pdf = writeScreenplayPdf();
        try {
            List<Scene> scenes = new ScriptParser().parse(pdf);
            assertEquals(2, scenes.size(), "two sluglines → two parsed scenes");

            BuildReport report = ScenePositionIndex.buildWithReport(pdf, scenes);

            assertEquals(2, report.detectedSluglineCount(),
                "position-aware pass should detect both sluglines");
            assertTrue(report.skipped().isEmpty(),
                "clean ASCII headings should reconcile exactly: " + report.skipped());

            ScenePositionIndex index = report.index();
            assertNotNull(index.get(1), "scene 1 positioned");
            assertEquals(0, index.get(1).headingPage(), "scene 1 on page 0");
            assertNotNull(index.get(2), "scene 2 positioned");

            // Transcript drawn from scene 1's dialogue should align fully.
            SpanResult span = index.findTranscriptSpanVerbose(
                1, "coffee please took you long enough");
            assertNotNull(span, "scene 1 is positioned, so result is non-null");
            assertTrue(span.matched(), "all words present in order → aligned");
            assertNotNull(span.span(), "matched span coordinates present");
            assertEquals(1.0, span.ratio(), 0.001, "every transcript word matched");

            // A transcript that doesn't appear in the scene should fall back.
            SpanResult miss = index.findTranscriptSpanVerbose(
                1, "helicopter explosion submarine velociraptor");
            assertNotNull(miss);
            assertFalse(miss.matched(), "no words align → fall back");
            assertNull(miss.span(), "no span when below threshold");
        } finally {
            pdf.delete();
        }
    }

    @Test
    void countMatchPairsByOrderEvenWhenHeadingTextDiffers() throws IOException {
        File pdf = writeScreenplayPdf();
        try {
            // Reproduces the shooting-script failure (Star Wars / Princess Bride):
            // the PDF's detected sluglines are "INT. KITCHEN - DAY" and
            // "EXT. PARKING LOT - NIGHT", but the parsed headings carry fused
            // margin scene numbers that exact-match rejects. Counts still agree
            // (2 == 2), so order-based pairing must position both anyway.
            List<Scene> mismatched = List.of(
                new Scene(1, "INT. KITCHEN - DAY99 99", "", List.of()),
                new Scene(2, "EXT. PARKING LOT - NIGHT100 100", "", List.of()));

            BuildReport report = ScenePositionIndex.buildWithReport(pdf, mismatched);

            assertTrue(report.skipped().isEmpty(),
                "equal counts should pair positionally, not by text: "
                    + report.skipped());
            ScenePositionIndex index = report.index();
            assertNotNull(index.get(1), "scene 1 positioned by order");
            assertNotNull(index.get(2), "scene 2 positioned by order");
            assertEquals(0, index.get(1).headingPage(), "scene 1 on page 0");
        } finally {
            pdf.delete();
        }
    }

    @Test
    void unmatchableHeadingIsReportedWithClosestDetected() throws IOException {
        File pdf = writeScreenplayPdf();
        try {
            List<Scene> parsed = new ScriptParser().parse(pdf);
            // Inject a scene whose heading does not exist in the PDF.
            List<Scene> withGhost = new ArrayList<>(parsed);
            withGhost.add(new Scene(99, "INT. KITCHEN - NIGHT", "", List.of()));

            BuildReport report = ScenePositionIndex.buildWithReport(pdf, withGhost);

            assertEquals(1, report.skipped().size(), "the ghost scene cannot align");
            ScenePositionIndex.SkippedScene s = report.skipped().get(0);
            assertEquals(99, s.sceneNumber());
            // Closest detected should be the real kitchen slugline it resembles.
            assertNotNull(s.closestDetected());
            assertTrue(s.closestDetected().toUpperCase().contains("KITCHEN"),
                "closest near-miss should surface the resembling slugline, got: "
                    + s.closestDetected());
        } finally {
            pdf.delete();
        }
    }

    private static File writeScreenplayPdf() throws IOException {
        File tmp = Files.createTempFile("bintro-diag-", ".pdf").toFile();
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.LETTER);
            doc.addPage(page);
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.COURIER);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(font, 12);
                cs.setLeading(16);
                cs.newLineAtOffset(72, 720);
                for (String line : SCREENPLAY_LINES) {
                    cs.showText(line);
                    cs.newLine();
                }
                cs.endText();
            }
            doc.save(tmp);
        }
        return tmp;
    }
}

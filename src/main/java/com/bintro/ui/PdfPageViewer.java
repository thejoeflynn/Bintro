package com.bintro.ui;

import com.bintro.matching.MatchType;
import com.bintro.parser.Scene;
import com.bintro.parser.ScenePositionIndex;
import com.bintro.parser.ScenePositionIndex.LinePosition;
import com.bintro.parser.ScenePositionIndex.ScenePosition;

import javafx.application.Platform;
import javafx.embed.swing.SwingFXUtils;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tooltip;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.scene.shape.Rectangle;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/**
 * Script-tab viewer for PDF screenplays. Shows <b>one page at a time</b> with
 * Prev / Next navigation and a page counter, plus a gutter column of clip-bar
 * indicators aligned to each scene's position on the visible page.
 *
 * <h2>Why pages instead of a continuous scroll</h2>
 * The previous lazy continuous-scroll layout positioned gutter bars over one
 * tall stacked strip using cross-page pixel coordinates. Lazy page rendering
 * and absolute bar placement fought over that shared coordinate space, which
 * made bars drift and pages render unpredictably. Treating each page as its
 * own coordinate space removes the whole class of bug: only the current page
 * renders, and its gutter bars are placed against that single page's height.
 *
 * <h2>Threading</h2>
 * <ul>
 *   <li>{@link #loadPdf(File)} may be called from a background thread; it opens
 *       the {@link PDDocument} synchronously then marshals UI updates back to
 *       the FX thread.</li>
 *   <li>{@link PDFRenderer#renderImage} runs on the {@link #renderPool}
 *       background thread.</li>
 *   <li>All other public methods must be called on the FX application
 *       thread.</li>
 * </ul>
 *
 * <p>Call {@link #dispose()} when the host stage closes to shut down the render
 * pool and release the open {@code PDDocument}.
 */
public class PdfPageViewer extends BorderPane {

    /** Render scale relative to the PDF's native 72 DPI. 1.0 ≈ on-screen 1:1. */
    private static final float RENDER_SCALE = 1.5f;
    private static final int BAR_WIDTH = 10;
    private static final int BAR_COL_GAP = 2;
    private static final double BAR_OPACITY = 0.8;

    /** Bar palette mirrored from theme.css's `-clip-N` custom properties. */
    private static final String[] CLIP_COLORS = {
        "#4a90d9", "#e07b54", "#5aaa6a", "#b07dd4", "#c8a830", "#4abcbc"
    };
    private static final String VISUAL_COLOR = "#c8a830";

    // ── Navigation chrome ──────────────────────────────────────────────
    private final Button prevButton = new Button("‹ Prev");
    private final Button nextButton = new Button("Next ›");
    private final Label pageLabel = new Label("— / —");
    private final ProgressIndicator renderSpinner = new ProgressIndicator();

    // ── Page surface ───────────────────────────────────────────────────
    /** Holds the rendered page image (or its loading placeholder). */
    private final StackPane pageHost = new StackPane();
    private final ImageView pageView = new ImageView();
    private final Label placeholderLabel = new Label("");
    /** Gutter column for the current page's clip bars. */
    private final Pane gutterPane = new Pane();
    /** Centred wrapper so a narrow page doesn't hug the left edge. */
    private final HBox pageRow = new HBox(8);
    private final ScrollPane pageScroll = new ScrollPane();

    // ── Document state ─────────────────────────────────────────────────
    /** PDF native page heights in points — to map index Y coords to pixels. */
    private final List<Double> pageHeightsPoints = new java.util.ArrayList<>();
    private final List<Double> pageWidthsPx = new java.util.ArrayList<>();
    private final List<Double> pageHeightsPx = new java.util.ArrayList<>();
    /** Rendered-image cache keyed by page index. */
    private final Map<Integer, Image> imageCache = new HashMap<>();
    /** Scene number → page index, populated by {@link #updateGutterBars}. */
    private final Map<Integer, Integer> sceneToPage = new HashMap<>();

    /** Current scenes / clip grouping, retained so a page flip can redraw bars. */
    private List<Scene> currentScenes = List.of();
    private Map<Integer, List<ClipMatchViewModel>> currentByScene = Map.of();

    private int pageCount = 0;
    private int currentPage = 0;

    private Consumer<String> onClipSelected = filename -> { };

    /** Pixel-accurate scene/line positions; null until indexing completes. */
    private volatile ScenePositionIndex positionIndex;

    /** Held open across renders so {@link PDFRenderer#renderImage} works on demand. */
    private volatile PDDocument openDoc;
    private volatile PDFRenderer renderer;
    private ExecutorService renderPool = newRenderPool();

    public PdfPageViewer() {
        getStyleClass().add("pdf-page-viewer");

        // ── Top: page navigation bar ──
        prevButton.getStyleClass().add("pdf-nav-button");
        nextButton.getStyleClass().add("pdf-nav-button");
        pageLabel.getStyleClass().add("pdf-page-label");
        prevButton.setOnAction(e -> showPage(currentPage - 1));
        nextButton.setOnAction(e -> showPage(currentPage + 1));

        renderSpinner.setPrefSize(16, 16);
        renderSpinner.setMaxSize(16, 16);
        renderSpinner.setVisible(false);

        Region navSpacerL = new Region();
        Region navSpacerR = new Region();
        HBox.setHgrow(navSpacerL, Priority.ALWAYS);
        HBox.setHgrow(navSpacerR, Priority.ALWAYS);
        HBox navBar = new HBox(10, prevButton, navSpacerL, pageLabel, renderSpinner,
            navSpacerR, nextButton);
        navBar.setAlignment(Pos.CENTER);
        navBar.setPadding(new Insets(6, 12, 6, 12));
        navBar.getStyleClass().add("pdf-nav-bar");
        setTop(navBar);

        // ── Center: the single page + its gutter, inside a scroll pane so a
        // tall page can still be panned vertically. ──
        pageView.setPreserveRatio(true);
        placeholderLabel.getStyleClass().add("pdf-placeholder-label");
        pageHost.getChildren().addAll(pageView, placeholderLabel);
        pageHost.getStyleClass().add("pdf-page-host");

        gutterPane.setMinWidth(BAR_WIDTH + BAR_COL_GAP);

        pageRow.setAlignment(Pos.TOP_CENTER);
        pageRow.setPadding(new Insets(12));
        pageRow.getChildren().addAll(gutterPane, pageHost);

        pageScroll.setContent(pageRow);
        pageScroll.setFitToWidth(true);
        pageScroll.setPannable(true);
        pageScroll.getStyleClass().add("pdf-page-scroll");
        setCenter(pageScroll);

        updateNavState();
    }

    private static ExecutorService newRenderPool() {
        return Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "pdf-render");
            t.setDaemon(true);
            return t;
        });
    }

    /** Click-callback receives the bar's clip filename. Defaults to no-op. */
    public void setOnClipSelected(Consumer<String> callback) {
        this.onClipSelected = callback == null ? f -> { } : callback;
    }

    /**
     * Opens the PDF, captures per-page dimensions, and shows the first page.
     * May be called from a background thread.
     */
    public synchronized void loadPdf(File pdfFile) throws IOException {
        // Cancel any in-flight renders from a previous PDF and re-create the
        // pool so future submissions aren't rejected.
        renderPool.shutdownNow();
        renderPool = newRenderPool();
        closeOpenDoc();

        Platform.runLater(this::clearAllState);

        PDDocument doc = Loader.loadPDF(pdfFile);
        this.openDoc = doc;
        this.renderer = new PDFRenderer(doc);

        int count = doc.getNumberOfPages();
        // dims columns: [widthPx, heightPx, heightPt].
        double[][] dims = new double[count][3];
        for (int i = 0; i < count; i++) {
            var mb = doc.getPage(i).getMediaBox();
            dims[i][0] = mb.getWidth() * RENDER_SCALE;
            dims[i][1] = mb.getHeight() * RENDER_SCALE;
            dims[i][2] = mb.getHeight();
        }

        Platform.runLater(() -> {
            pageCount = count;
            for (double[] dim : dims) {
                pageWidthsPx.add(dim[0]);
                pageHeightsPx.add(dim[1]);
                pageHeightsPoints.add(dim[2]);
            }
            currentPage = 0;
            showPage(0);
        });
    }

    /**
     * Backwards-compatible overload. The {@code scale} argument is ignored —
     * the viewer now uses {@link #RENDER_SCALE} uniformly.
     */
    public void loadPdf(File pdfFile, float ignored) throws IOException {
        loadPdf(pdfFile);
    }

    /** Should only be called from FX thread. */
    private void clearAllState() {
        pageView.setImage(null);
        gutterPane.getChildren().clear();
        pageHeightsPoints.clear();
        pageWidthsPx.clear();
        pageHeightsPx.clear();
        imageCache.clear();
        sceneToPage.clear();
        currentScenes = List.of();
        currentByScene = Map.of();
        positionIndex = null;
        pageCount = 0;
        currentPage = 0;
        updateNavState();
    }

    /**
     * Switches to {@code pageIdx} (clamped), sizes the page surface, draws the
     * cached image (or renders it on demand), and repaints the gutter bars for
     * that page.
     */
    private void showPage(int pageIdx) {
        if (pageCount <= 0) {
            return;
        }
        int idx = Math.max(0, Math.min(pageCount - 1, pageIdx));
        currentPage = idx;

        double w = pageWidthsPx.get(idx);
        double h = pageHeightsPx.get(idx);
        pageHost.setPrefSize(w, h);
        pageHost.setMinSize(w, h);
        pageHost.setMaxSize(w, h);
        pageView.setFitWidth(w);
        gutterPane.setMinHeight(h);
        gutterPane.setPrefHeight(h);
        gutterPane.setMaxHeight(h);

        Image cached = imageCache.get(idx);
        if (cached != null) {
            pageView.setImage(cached);
            placeholderLabel.setText("");
            renderSpinner.setVisible(false);
        } else {
            pageView.setImage(null);
            placeholderLabel.setText("Rendering page " + (idx + 1) + "…");
            renderSpinner.setVisible(true);
            submitRender(idx);
        }

        pageScroll.setVvalue(0);
        drawGutterForCurrentPage();
        updateNavState();
    }

    private void updateNavState() {
        boolean hasDoc = pageCount > 0;
        prevButton.setDisable(!hasDoc || currentPage <= 0);
        nextButton.setDisable(!hasDoc || currentPage >= pageCount - 1);
        pageLabel.setText(hasDoc
            ? (currentPage + 1) + " / " + pageCount
            : "— / —");
    }

    private void submitRender(int pageIdx) {
        ExecutorService pool = this.renderPool;
        PDFRenderer r = this.renderer;
        if (pool == null || r == null || pool.isShutdown()) {
            return;
        }
        try {
            pool.submit(() -> renderPage(pageIdx, r));
        } catch (RejectedExecutionException e) {
            // Pool was shut down between check and submit; ignore — a later
            // page flip will re-submit.
        }
    }

    /** Runs on {@link #renderPool}. */
    private void renderPage(int pageIdx, PDFRenderer r) {
        if (Thread.currentThread().isInterrupted()) {
            return;
        }
        try {
            BufferedImage img = r.renderImage(pageIdx, RENDER_SCALE);
            if (Thread.currentThread().isInterrupted()) {
                return;
            }
            Image fxImage = SwingFXUtils.toFXImage(img, null);
            Platform.runLater(() -> attachPageImage(pageIdx, fxImage));
        } catch (Exception e) {
            if (!(e instanceof InterruptedException)) {
                System.err.println("PdfPageViewer: render failed for page "
                    + pageIdx + ": " + e);
            }
        }
    }

    /** FX-thread continuation of {@link #renderPage}. */
    private void attachPageImage(int pageIdx, Image image) {
        imageCache.put(pageIdx, image);
        if (pageIdx == currentPage) {
            pageView.setImage(image);
            placeholderLabel.setText("");
            renderSpinner.setVisible(false);
        }
    }

    /**
     * Hands the viewer a fresh {@link ScenePositionIndex} produced off the FX
     * thread; pass {@code null} to revert to heuristic bar placement.
     */
    public void setPositionIndex(ScenePositionIndex index) {
        this.positionIndex = index;
    }

    /**
     * Rebuilds the scene→page map from the current clip-match state and
     * repaints the visible page's gutter bars. Retains {@code scenes} and
     * {@code byScene} so flipping pages can redraw without another call.
     */
    public void updateGutterBars(List<Scene> scenes,
                                 Map<Integer, List<ClipMatchViewModel>> byScene) {
        currentScenes = scenes == null ? List.of() : scenes;
        currentByScene = byScene == null ? Map.of() : byScene;

        sceneToPage.clear();
        if (pageCount <= 0 || currentScenes.isEmpty()) {
            gutterPane.getChildren().clear();
            return;
        }

        // Pre-compute scene → page (used by scrollToScene). Indexed scenes get
        // the real heading page; un-indexed scenes use the uniform heuristic.
        int totalScenes = currentScenes.size();
        for (int si = 0; si < currentScenes.size(); si++) {
            Scene scene = currentScenes.get(si);
            int pageNum = uniformPageFor(si, totalScenes, pageCount);
            if (positionIndex != null) {
                ScenePosition pos = positionIndex.get(scene.sceneNumber());
                if (pos != null && pos.headingPage() >= 0 && pos.headingPage() < pageCount) {
                    pageNum = pos.headingPage();
                }
            }
            sceneToPage.put(scene.sceneNumber(), pageNum);
        }

        drawGutterForCurrentPage();
    }

    /**
     * Draws only the bars that intersect {@link #currentPage}. A clip whose
     * scene spans multiple pages contributes a segment on each page it covers.
     */
    private void drawGutterForCurrentPage() {
        gutterPane.getChildren().clear();
        if (pageCount <= 0 || currentScenes.isEmpty()) {
            return;
        }
        for (Scene scene : currentScenes) {
            List<ClipMatchViewModel> sceneClips = currentByScene.getOrDefault(
                scene.sceneNumber(), List.of());
            if (sceneClips.isEmpty()) {
                continue;
            }
            for (int clipIdx = 0; clipIdx < sceneClips.size(); clipIdx++) {
                ClipMatchViewModel vm = sceneClips.get(clipIdx);
                BarRange range = resolveBarRange(scene, vm, currentScenes);
                if (range == null) {
                    continue;
                }
                if (currentPage < range.startPage() || currentPage > range.endPage()) {
                    continue;
                }
                double pageHeightPx = pageHeightsPx.get(currentPage);
                double segStart = currentPage == range.startPage() ? range.startYPx() : 0.0;
                double segEnd = currentPage == range.endPage() ? range.endYPx() : pageHeightPx;
                segStart = Math.max(0.0, Math.min(pageHeightPx, segStart));
                segEnd = Math.max(0.0, Math.min(pageHeightPx, segEnd));
                double segHeight = Math.max(8.0, segEnd - segStart);

                Rectangle bar = buildBar(vm, clipIdx, segHeight);
                bar.setLayoutX(clipIdx * (BAR_WIDTH + BAR_COL_GAP));
                bar.setLayoutY(segStart);
                gutterPane.getChildren().add(bar);
            }
        }
    }

    private int uniformPageFor(int sceneIdx, int totalScenes, int totalPages) {
        if (totalScenes <= 0 || totalPages <= 0) {
            return 0;
        }
        return Math.min(totalPages - 1, (sceneIdx * totalPages) / totalScenes);
    }

    /**
     * Resolves a clip's bar coverage as a page+Y rectangle in <em>pixel</em>
     * coordinates. Tries the position index first, then the scene's full
     * extent, and finally a uniform per-page slot if no index is available.
     */
    private BarRange resolveBarRange(Scene scene, ClipMatchViewModel vm, List<Scene> scenes) {
        if (positionIndex != null) {
            ScenePosition pos = positionIndex.get(scene.sceneNumber());
            if (pos != null && !pos.lines().isEmpty()) {
                if (vm.matchType() != MatchType.VISUAL) {
                    float[] span = positionIndex.findTranscriptSpan(
                        scene.sceneNumber(), vm.transcript());
                    if (span != null) {
                        return barRangeFromPoints((int) span[0], span[1],
                            (int) span[2], span[3]);
                    }
                }
                LinePosition last = pos.lines().get(pos.lines().size() - 1);
                return barRangeFromPoints(pos.headingPage(), pos.headingY(),
                    last.page(), last.y());
            }
        }
        return heuristicBarRange(scene, scenes);
    }

    /** Converts a PDF-points (page, Y) range into pixel coordinates. */
    private BarRange barRangeFromPoints(int startPage, float startYPt,
                                        int endPage, float endYPt) {
        int sp = clampPage(startPage);
        int ep = clampPage(endPage);
        if (sp > ep) {
            int swap = sp;
            sp = ep;
            ep = swap;
        }
        double startYPx = startYPt * RENDER_SCALE;
        double endYPx = endYPt * RENDER_SCALE;
        return new BarRange(sp, startYPx, ep, endYPx);
    }

    private int clampPage(int p) {
        if (p < 0) {
            return 0;
        }
        if (p >= pageCount) {
            return pageCount - 1;
        }
        return p;
    }

    /**
     * Heuristic fallback: one bar slot per scene per page, equal slot heights.
     * Used when the position index isn't available or lacks the scene.
     */
    private BarRange heuristicBarRange(Scene scene, List<Scene> scenes) {
        int totalScenes = scenes.size();
        Integer sceneIdxBoxed = null;
        for (int i = 0; i < scenes.size(); i++) {
            if (scenes.get(i).sceneNumber() == scene.sceneNumber()) {
                sceneIdxBoxed = i;
                break;
            }
        }
        if (sceneIdxBoxed == null) {
            return null;
        }
        int sceneIdx = sceneIdxBoxed;
        int pageIdx = uniformPageFor(sceneIdx, totalScenes, pageCount);

        int scenesOnPage = 0;
        int slotIdx = 0;
        for (int i = 0; i < scenes.size(); i++) {
            int p = uniformPageFor(i, totalScenes, pageCount);
            if (p == pageIdx) {
                if (i == sceneIdx) {
                    slotIdx = scenesOnPage;
                }
                scenesOnPage++;
            }
        }
        scenesOnPage = Math.max(1, scenesOnPage);
        double pageHeightPx = pageHeightsPx.get(pageIdx);
        double slotHeight = pageHeightPx / scenesOnPage;
        double yTop = slotIdx * slotHeight;
        return new BarRange(pageIdx, yTop, pageIdx, yTop + slotHeight);
    }

    /** Inclusive page range with pixel Y bounds. */
    private record BarRange(int startPage, double startYPx, int endPage, double endYPx) {
    }

    private Rectangle buildBar(ClipMatchViewModel vm, int clipIdx, double height) {
        Rectangle bar = new Rectangle(BAR_WIDTH, Math.max(1.0, height));
        if (vm.matchType() == MatchType.VISUAL) {
            bar.setFill(Color.TRANSPARENT);
            bar.setStroke(Color.web(VISUAL_COLOR));
            bar.setStrokeWidth(2);
            bar.getStrokeDashArray().setAll(4.0, 3.0);
        } else {
            bar.setFill(Color.web(CLIP_COLORS[clipIdx % CLIP_COLORS.length]));
        }
        bar.setArcWidth(4);
        bar.setArcHeight(4);
        bar.setOpacity(BAR_OPACITY);
        bar.setCursor(Cursor.HAND);
        bar.setOnMouseEntered(e -> bar.setOpacity(1.0));
        bar.setOnMouseExited(e -> bar.setOpacity(BAR_OPACITY));

        String filename = vm.getFilename();
        Tooltip.install(bar, new Tooltip(filename == null ? "" : filename));
        bar.setOnMouseClicked(e -> {
            if (filename != null) {
                onClipSelected.accept(filename);
            }
        });
        return bar;
    }

    /** Jumps to the page that contains the target scene. */
    public void scrollToScene(int sceneNumber) {
        if (pageCount <= 0) {
            return;
        }
        Integer pageBoxed = sceneToPage.get(sceneNumber);
        int page = pageBoxed == null ? 0 : pageBoxed;
        showPage(page);
    }

    /**
     * Shuts down the render pool and closes the open document. Call from the
     * host stage's close-request handler.
     */
    public void dispose() {
        renderPool.shutdownNow();
        closeOpenDoc();
    }

    private void closeOpenDoc() {
        PDDocument doc = this.openDoc;
        this.openDoc = null;
        this.renderer = null;
        if (doc != null) {
            try {
                doc.close();
            } catch (IOException ignored) {
                // Best-effort during teardown.
            }
        }
    }
}

package com.bintro.ui;

import com.bintro.matching.MatchType;
import com.bintro.parser.Scene;
import com.bintro.parser.ScenePositionIndex;
import com.bintro.parser.ScenePositionIndex.LinePosition;
import com.bintro.parser.ScenePositionIndex.ScenePosition;

import javafx.application.Platform;
import javafx.embed.swing.SwingFXUtils;
import javafx.geometry.Bounds;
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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/**
 * Script-tab viewer for PDF screenplays. Shows <b>one page at a time</b>,
 * scaled to <b>fit the available space</b> by default (whole page visible,
 * centred, letter-boxed) the way macOS Preview's "fit page" does — with Prev /
 * Next navigation, a page counter, and <b>zoom in / out</b> controls.
 *
 * <h2>Zoom</h2>
 * The page renders at a crisp scale, but is <em>displayed</em> at
 * {@code fitScale × zoom}, where {@code fitScale} is the scale that fits the
 * page into the current viewport and {@code zoom == 1.0} is "fit". Zooming past
 * 1.0 makes the page larger than the viewport, and the surrounding
 * {@link ScrollPane} reveals scrollbars. "Fit" resets {@code zoom} to 1.0.
 * Display scale is recomputed on every viewport resize, so the page reflows
 * correctly when the window or split is dragged.
 *
 * <h2>Gutter bars</h2>
 * Clip bars overlay the page's left edge and are positioned as fractions of the
 * displayed page (Y values from {@link ScenePositionIndex} are PDF points,
 * top-down), so they track the page at any zoom.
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

    /** Render scale relative to the PDF's native 72 DPI — for crisp downscaling. */
    private static final float RENDER_SCALE = 2.0f;
    private static final int BAR_WIDTH = 9;
    private static final int BAR_COL_GAP = 2;
    private static final double BAR_OPACITY = 0.85;
    /** Breathing room around the fitted page, in display px. */
    private static final double PAGE_MARGIN = 14;

    private static final double ZOOM_STEP = 1.25;
    private static final double MIN_ZOOM = 0.5;
    private static final double MAX_ZOOM = 4.0;

    /** Bar palette mirrored from theme.css's `-clip-N` custom properties. */
    private static final String[] CLIP_COLORS = {
        "#4a90d9", "#e07b54", "#5aaa6a", "#b07dd4", "#c8a830", "#4abcbc"
    };
    private static final String VISUAL_COLOR = "#c8a830";

    // ── Navigation / zoom chrome ───────────────────────────────────────
    private final Button prevButton = new Button("‹ Prev");
    private final Button nextButton = new Button("Next ›");
    private final Label pageLabel = new Label("— / —");
    private final ProgressIndicator renderSpinner = new ProgressIndicator();
    private final Button zoomOutButton = new Button("−");
    private final Button zoomInButton = new Button("+");
    private final Button fitButton = new Button("Fit");
    private final Label zoomLabel = new Label("100%");

    // ── Page surface ───────────────────────────────────────────────────
    private final ScrollPane scroll = new ScrollPane();
    private final StackPane centerWrap = new StackPane();
    private final Pane pageHolder = new Pane();
    private final ImageView pageView = new ImageView();
    private final Pane gutterPane = new Pane();
    private final Label placeholderLabel = new Label("");

    // ── Document state ─────────────────────────────────────────────────
    /** PDF native page heights in points — to map index Y coords to fractions. */
    private final List<Double> pageHeightsPoints = new ArrayList<>();
    /** Rendered-image cache keyed by page index. */
    private final Map<Integer, Image> imageCache = new HashMap<>();
    /** Scene number → page index, populated by {@link #updateGutterBars}. */
    private final Map<Integer, Integer> sceneToPage = new HashMap<>();

    /** Current scenes / clip grouping, retained so a page flip can redraw bars. */
    private List<Scene> currentScenes = List.of();
    private Map<Integer, List<ClipMatchViewModel>> currentByScene = Map.of();

    private int pageCount = 0;
    private int currentPage = 0;
    private double zoom = 1.0;

    private Consumer<String> onClipSelected = filename -> { };

    /** Pixel-accurate scene/line positions; null until indexing completes. */
    private volatile ScenePositionIndex positionIndex;

    /** Held open across renders so {@link PDFRenderer#renderImage} works on demand. */
    private volatile PDDocument openDoc;
    private volatile PDFRenderer renderer;
    private ExecutorService renderPool = newRenderPool();

    public PdfPageViewer() {
        getStyleClass().add("pdf-page-viewer");

        // ── Top: page navigation + zoom bar ──
        prevButton.getStyleClass().add("pdf-nav-button");
        nextButton.getStyleClass().add("pdf-nav-button");
        zoomOutButton.getStyleClass().add("pdf-nav-button");
        zoomInButton.getStyleClass().add("pdf-nav-button");
        fitButton.getStyleClass().add("pdf-nav-button");
        pageLabel.getStyleClass().add("pdf-page-label");
        zoomLabel.getStyleClass().add("pdf-page-label");

        prevButton.setOnAction(e -> showPage(currentPage - 1));
        nextButton.setOnAction(e -> showPage(currentPage + 1));
        zoomOutButton.setOnAction(e -> setZoom(zoom / ZOOM_STEP));
        zoomInButton.setOnAction(e -> setZoom(zoom * ZOOM_STEP));
        fitButton.setOnAction(e -> setZoom(1.0));

        zoomOutButton.setTooltip(new Tooltip("Zoom out"));
        zoomInButton.setTooltip(new Tooltip("Zoom in"));
        fitButton.setTooltip(new Tooltip("Fit page to window"));

        renderSpinner.setPrefSize(16, 16);
        renderSpinner.setMaxSize(16, 16);
        renderSpinner.setVisible(false);

        Region navSpacerL = new Region();
        Region navSpacerR = new Region();
        HBox.setHgrow(navSpacerL, Priority.ALWAYS);
        HBox.setHgrow(navSpacerR, Priority.ALWAYS);
        HBox navBar = new HBox(8, prevButton, nextButton, navSpacerL,
            pageLabel, renderSpinner, navSpacerR,
            zoomOutButton, zoomLabel, zoomInButton, fitButton);
        navBar.setAlignment(Pos.CENTER);
        navBar.setPadding(new Insets(6, 12, 6, 12));
        navBar.getStyleClass().add("pdf-nav-bar");
        setTop(navBar);

        // ── Center: scrollable, centred page surface ──
        pageView.setPreserveRatio(true);
        pageView.setSmooth(true);
        placeholderLabel.getStyleClass().add("pdf-placeholder-label");

        gutterPane.setPickOnBounds(false);
        pageHolder.getChildren().addAll(pageView, gutterPane);
        pageHolder.getStyleClass().add("pdf-page-holder");

        centerWrap.getChildren().addAll(pageHolder, placeholderLabel);
        centerWrap.setPadding(new Insets(PAGE_MARGIN));
        centerWrap.getStyleClass().add("pdf-page-canvas");

        scroll.setContent(centerWrap);
        scroll.setFitToWidth(true);
        scroll.setFitToHeight(true);
        scroll.setPannable(true);
        scroll.getStyleClass().add("pdf-page-scroll");
        setCenter(scroll);

        // Re-fit whenever the viewport changes size.
        scroll.viewportBoundsProperty().addListener((o, a, b) -> relayoutPage());

        updateNavState();
        updateZoomState();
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
     * Opens the PDF, captures per-page heights, and shows the first page. May
     * be called from a background thread.
     */
    public synchronized void loadPdf(File pdfFile) throws IOException {
        renderPool.shutdownNow();
        renderPool = newRenderPool();
        closeOpenDoc();

        Platform.runLater(this::clearAllState);

        PDDocument doc = Loader.loadPDF(pdfFile);
        this.openDoc = doc;
        this.renderer = new PDFRenderer(doc);

        int count = doc.getNumberOfPages();
        double[] heightsPt = new double[count];
        for (int i = 0; i < count; i++) {
            heightsPt[i] = doc.getPage(i).getMediaBox().getHeight();
        }

        Platform.runLater(() -> {
            pageCount = count;
            for (double hpt : heightsPt) {
                pageHeightsPoints.add(hpt);
            }
            currentPage = 0;
            zoom = 1.0;
            updateZoomState();
            showPage(0);
        });
    }

    /**
     * Backwards-compatible overload. The {@code scale} argument is ignored —
     * the viewer renders at {@link #RENDER_SCALE} and displays fit-to-window.
     */
    public void loadPdf(File pdfFile, float ignored) throws IOException {
        loadPdf(pdfFile);
    }

    /** FX thread only. */
    private void clearAllState() {
        pageView.setImage(null);
        gutterPane.getChildren().clear();
        pageHeightsPoints.clear();
        imageCache.clear();
        sceneToPage.clear();
        currentScenes = List.of();
        currentByScene = Map.of();
        positionIndex = null;
        pageCount = 0;
        currentPage = 0;
        zoom = 1.0;
        updateNavState();
        updateZoomState();
        relayoutPage();
    }

    private void setZoom(double newZoom) {
        double clamped = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, newZoom));
        if (Math.abs(clamped - zoom) < 0.0001) {
            return;
        }
        zoom = clamped;
        updateZoomState();
        relayoutPage();
    }

    /**
     * Switches to {@code pageIdx} (clamped), drawing its cached image or
     * rendering it on demand, then re-fitting it to the viewport.
     */
    private void showPage(int pageIdx) {
        if (pageCount <= 0) {
            return;
        }
        int idx = Math.max(0, Math.min(pageCount - 1, pageIdx));
        currentPage = idx;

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
        // New page starts at the top.
        scroll.setVvalue(0);
        scroll.setHvalue(0);
        updateNavState();
        relayoutPage();
    }

    private void updateNavState() {
        boolean hasDoc = pageCount > 0;
        prevButton.setDisable(!hasDoc || currentPage <= 0);
        nextButton.setDisable(!hasDoc || currentPage >= pageCount - 1);
        pageLabel.setText(hasDoc
            ? (currentPage + 1) + " / " + pageCount
            : "— / —");
    }

    private void updateZoomState() {
        boolean hasDoc = pageCount > 0;
        zoomOutButton.setDisable(!hasDoc || zoom <= MIN_ZOOM + 0.0001);
        zoomInButton.setDisable(!hasDoc || zoom >= MAX_ZOOM - 0.0001);
        fitButton.setDisable(!hasDoc || Math.abs(zoom - 1.0) < 0.0001);
        zoomLabel.setText(Math.round(zoom * 100) + "%");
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
            // Pool shut down between check and submit; a later flip re-submits.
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
            relayoutPage();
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
        if (pageCount > 0 && !currentScenes.isEmpty()) {
            int totalScenes = currentScenes.size();
            for (int si = 0; si < currentScenes.size(); si++) {
                Scene scene = currentScenes.get(si);
                int pageNum = uniformPageFor(si, totalScenes, pageCount);
                if (positionIndex != null) {
                    ScenePosition pos = positionIndex.get(scene.sceneNumber());
                    if (pos != null && pos.headingPage() >= 0
                        && pos.headingPage() < pageCount) {
                        pageNum = pos.headingPage();
                    }
                }
                sceneToPage.put(scene.sceneNumber(), pageNum);
            }
        }
        relayoutPage();
    }

    private int uniformPageFor(int sceneIdx, int totalScenes, int totalPages) {
        if (totalScenes <= 0 || totalPages <= 0) {
            return 0;
        }
        return Math.min(totalPages - 1, (sceneIdx * totalPages) / totalScenes);
    }

    /**
     * Re-fits the current page into the viewport at the current zoom and
     * repaints its gutter bars. Cheap enough to call on every resize / zoom /
     * page change.
     */
    private void relayoutPage() {
        Image img = pageView.getImage();
        if (img == null || pageCount <= 0) {
            pageHolder.setVisible(false);
            pageHolder.setManaged(false);
            placeholderLabel.setVisible(true);
            gutterPane.getChildren().clear();
            return;
        }
        placeholderLabel.setVisible(false);
        pageHolder.setVisible(true);
        pageHolder.setManaged(true);

        Bounds vp = scroll.getViewportBounds();
        double vpW = vp == null ? 0 : vp.getWidth();
        double vpH = vp == null ? 0 : vp.getHeight();
        if (vpW <= 0 || vpH <= 0) {
            // Viewport not measured yet — the bounds listener will re-run us.
            return;
        }

        double iw = img.getWidth();
        double ih = img.getHeight();
        double availW = Math.max(1, vpW - 2 * PAGE_MARGIN);
        double availH = Math.max(1, vpH - 2 * PAGE_MARGIN);
        double fitScale = Math.min(availW / iw, availH / ih);
        if (!(fitScale > 0) || Double.isInfinite(fitScale)) {
            fitScale = 1;
        }
        double dw = Math.floor(iw * fitScale * zoom);
        double dh = Math.floor(ih * fitScale * zoom);

        pageHolder.setMinSize(dw, dh);
        pageHolder.setPrefSize(dw, dh);
        pageHolder.setMaxSize(dw, dh);

        pageView.setFitWidth(dw);
        pageView.setFitHeight(dh);
        pageView.setLayoutX(0);
        pageView.setLayoutY(0);

        gutterPane.setMinSize(dw, dh);
        gutterPane.setPrefSize(dw, dh);
        gutterPane.setMaxSize(dw, dh);
        gutterPane.setLayoutX(0);
        gutterPane.setLayoutY(0);

        drawBars(dh);
    }

    /** Rebuilds the visible page's clip bars at the current display height. */
    private void drawBars(double displayedHeightPx) {
        gutterPane.getChildren().clear();
        if (pageCount <= 0 || currentScenes.isEmpty()) {
            return;
        }
        double pageHpt = pageHeightPt(currentPage);
        for (Scene scene : currentScenes) {
            List<ClipMatchViewModel> sceneClips = currentByScene.getOrDefault(
                scene.sceneNumber(), List.of());
            if (sceneClips.isEmpty()) {
                continue;
            }
            for (int clipIdx = 0; clipIdx < sceneClips.size(); clipIdx++) {
                ClipMatchViewModel vm = sceneClips.get(clipIdx);
                BarRange range = resolveBarRange(scene, vm, currentScenes);
                if (range == null
                    || currentPage < range.startPage()
                    || currentPage > range.endPage()) {
                    continue;
                }
                double segStartPt = currentPage == range.startPage()
                    ? range.startYpt() : 0.0;
                double segEndPt = currentPage == range.endPage()
                    ? range.endYpt() : pageHpt;
                segStartPt = Math.max(0.0, Math.min(pageHpt, segStartPt));
                segEndPt = Math.max(0.0, Math.min(pageHpt, segEndPt));
                if (segEndPt < segStartPt) {
                    double swap = segStartPt;
                    segStartPt = segEndPt;
                    segEndPt = swap;
                }
                double yTop = segStartPt / pageHpt * displayedHeightPx;
                double yBot = segEndPt / pageHpt * displayedHeightPx;
                double segHeight = Math.max(6.0, yBot - yTop);

                Rectangle bar = buildBar(vm, clipIdx, segHeight);
                bar.setLayoutX(2 + clipIdx * (BAR_WIDTH + BAR_COL_GAP));
                bar.setLayoutY(yTop);
                gutterPane.getChildren().add(bar);
            }
        }
    }

    /**
     * Resolves a clip's bar coverage as a page+Y rectangle in PDF <em>points</em>
     * (top-down). Tries the position index first, then the scene's full extent,
     * and finally a uniform per-page slot if no index is available.
     */
    private BarRange resolveBarRange(Scene scene, ClipMatchViewModel vm, List<Scene> scenes) {
        if (positionIndex != null) {
            ScenePosition pos = positionIndex.get(scene.sceneNumber());
            if (pos != null && !pos.lines().isEmpty()) {
                if (vm.matchType() != MatchType.VISUAL) {
                    float[] span = positionIndex.findTranscriptSpan(
                        scene.sceneNumber(), vm.transcript());
                    if (span != null) {
                        return new BarRange(clampPage((int) span[0]), span[1],
                            clampPage((int) span[2]), span[3]);
                    }
                }
                LinePosition last = pos.lines().get(pos.lines().size() - 1);
                return new BarRange(clampPage(pos.headingPage()), pos.headingY(),
                    clampPage(last.page()), last.y());
            }
        }
        return heuristicBarRange(scene, scenes);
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
     * Heuristic fallback (points): one bar slot per scene per page, equal slot
     * heights. Used when the position index isn't available or lacks the scene.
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
        double pageHpt = pageHeightPt(pageIdx);
        double slotHeight = pageHpt / scenesOnPage;
        double yTop = slotIdx * slotHeight;
        return new BarRange(pageIdx, (float) yTop, pageIdx, (float) (yTop + slotHeight));
    }

    private double pageHeightPt(int pageIdx) {
        if (pageIdx < 0 || pageIdx >= pageHeightsPoints.size()) {
            return 792.0; // US Letter fallback
        }
        Double h = pageHeightsPoints.get(pageIdx);
        return h == null || h <= 0 ? 792.0 : h;
    }

    /** Inclusive page range with Y bounds in PDF points (top-down). */
    private record BarRange(int startPage, float startYpt, int endPage, float endYpt) {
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

    /** Jumps to the page that contains the target scene's heading. */
    public void scrollToScene(int sceneNumber) {
        if (pageCount <= 0) {
            return;
        }
        Integer pageBoxed = sceneToPage.get(sceneNumber);
        showPage(pageBoxed == null ? 0 : pageBoxed);
    }

    /**
     * Jumps to the page where this clip's matched dialogue actually sits — the
     * start of its transcript span — rather than the scene heading. On long
     * scenes (common in shooting scripts where many beats share one slugline)
     * the heading can be pages away from the matched line, so heading-only
     * navigation feels misaligned. Falls back to the scene heading page when no
     * span is available.
     */
    public void scrollToClip(ClipMatchViewModel vm) {
        if (pageCount <= 0 || vm == null) {
            return;
        }
        Scene scene = sceneByNumber(vm.sceneNumber());
        if (scene != null) {
            BarRange range = resolveBarRange(scene, vm, currentScenes);
            if (range != null) {
                showPage(range.startPage());
                return;
            }
        }
        scrollToScene(vm.sceneNumber());
    }

    private Scene sceneByNumber(int sceneNumber) {
        for (Scene s : currentScenes) {
            if (s.sceneNumber() == sceneNumber) {
                return s;
            }
        }
        return null;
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

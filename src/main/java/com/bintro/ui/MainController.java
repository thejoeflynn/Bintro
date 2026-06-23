package com.bintro.ui;

import com.bintro.App;
import com.bintro.RecentProjects;
import com.bintro.export.ClipMatch;
import com.bintro.export.Exporter;
import com.bintro.matching.BackendProbe;
import com.bintro.matching.MatchResult;
import com.bintro.matching.MatchType;
import com.bintro.matching.SceneMatcher;
import com.bintro.matching.VisualMatcher;
import com.bintro.media.Clip;
import com.bintro.media.MediaScanner;
import com.bintro.media.ScanResult;
import com.bintro.parser.Scene;
import com.bintro.parser.ScenePositionIndex;
import com.bintro.parser.ScriptParser;
import com.bintro.project.ProjectFile;
import com.bintro.transcription.Transcriber;

import javafx.animation.FadeTransition;
import javafx.animation.Interpolator;
import javafx.animation.PauseTransition;
import javafx.animation.ScaleTransition;
import javafx.animation.SequentialTransition;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.concurrent.Task;
import javafx.concurrent.Worker;
import javafx.fxml.FXML;
import javafx.fxml.FXMLLoader;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Parent;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuBar;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.cell.TextFieldTableCell;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.Dragboard;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Rectangle;
import javafx.scene.web.WebView;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.util.Duration;
import javafx.util.converter.IntegerStringConverter;
import netscape.javascript.JSObject;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Drives the Bintro UI in two distinct phases:
 *
 * <ol>
 *   <li><b>Phase 1 — Analysis (Run button):</b> transcribe each clip, route
 *       it to the dialogue or visual matcher, populate the review table.</li>
 *   <li><b>Phase 2 — Export (Export button):</b> read the (possibly user-corrected)
 *       scene numbers out of the table and copy footage into per-scene folders.</li>
 * </ol>
 *
 * <p>Export is disabled until Phase 1 succeeds, and is disabled again whenever
 * the user re-selects footage or a script (which invalidates Phase 1 results).
 */
public class MainController {

    private static final String MAIN_FXML = "/fxml/MainView.fxml";
    private static final String LOGO_RESOURCE = "/images/bintro-logo.png";
    private static final String VERSION_STRING = "0.1.0 — Early Preview";

    @FXML private MenuBar menuBar;
    @FXML private javafx.scene.control.MenuItem exportMenuItem;
    @FXML private javafx.scene.control.MenuItem saveProjectMenuItem;
    @FXML private javafx.scene.control.RadioMenuItem themeLight;
    @FXML private javafx.scene.control.RadioMenuItem themeDark;
    @FXML private javafx.scene.control.RadioMenuItem themeNavy;
    @FXML private javafx.scene.control.RadioMenuItem themeForest;
    @FXML private Button selectFootageButton;
    @FXML private Button selectScriptButton;
    @FXML private Button runButton;
    @FXML private Button cancelButton;
    @FXML private Button exportButton;

    /** The in-flight analysis task; null/done when idle. Drives Cancel. */
    private Task<Void> analysisTask;

    /** User-chosen export destination, remembered for the session. */
    private File exportDestination;

    /** Saved matches awaiting restore onto the table once footage + script
     *  finish loading (set by {@link #openProject}; null otherwise). */
    private List<ProjectFile.Match> pendingRestore;

    /**
     * Defers the heavyweight MediaPlayer construction so arrow-keying
     * through the table doesn't build and dispose a player per row.
     * Panel visibility stays immediate — only the load is debounced.
     */
    private final javafx.animation.PauseTransition videoLoadDebounce =
        new javafx.animation.PauseTransition(javafx.util.Duration.millis(250));

    @FXML private TableView<ClipMatchViewModel> clipTable;
    @FXML private TableColumn<ClipMatchViewModel, String> clipCol;
    @FXML private TableColumn<ClipMatchViewModel, String> exportNameCol;
    @FXML private TableColumn<ClipMatchViewModel, String> transcriptCol;
    @FXML private TableColumn<ClipMatchViewModel, MatchType> typeCol;
    @FXML private TableColumn<ClipMatchViewModel, Integer> sceneNumberCol;
    @FXML private TableColumn<ClipMatchViewModel, String> sceneHeadingCol;

    @FXML private ListView<String> sceneList;
    @FXML private Label statusLabel;
    @FXML private Label pathLabel;
    @FXML private Label countBadge;
    @FXML private Label footageCountLabel;
    @FXML private ProgressBar progressBar;
    @FXML private TextArea transcriptLog;
    @FXML private StackPane scriptStack;
    @FXML private WebView scriptWebView;
    @FXML private BorderPane mainRoot;
    @FXML private HBox toolbar;
    @FXML private StackPane centerStack;
    @FXML private SplitPane workspaceSplit;
    @FXML private SplitPane leftVerticalSplit;
    @FXML private StackPane videoSlot;
    @FXML private TabPane rightTabPane;
    @FXML private Tab transcriptTab;
    @FXML private javafx.scene.control.MenuItem editInputsMenuItem;

    // ── Setup screen (shown before the first run) ──
    @FXML private VBox setupPane;
    @FXML private VBox footageZone;
    @FXML private VBox scriptZone;
    @FXML private Label footageZoneStatus;
    @FXML private Label scriptZoneStatus;
    @FXML private Label setupStatusLabel;
    @FXML private Button setupRunButton;

    // ── Full-window loading overlay (shown while analysis runs) ──
    @FXML private VBox loadingOverlay;
    @FXML private Label overlayStatusLabel;
    @FXML private ProgressBar overlayProgressBar;
    @FXML private Button overlayCancelButton;

    /** Branded logo-boil animation injected at the top of the loading overlay. */
    private LoadingAnimation loadingAnimation;
    /** Lazily-built keyboard-shortcuts overlay (Help → Keyboard Shortcuts). */
    private StackPane shortcutsOverlay;
    /** Lazily-built completion flourish overlay. */
    private StackPane flourishOverlay;

    /** Divider position when the video preview opens from collapsed. */
    private static final double VIDEO_DIVIDER_OPEN = 0.62;

    /** Docked video preview, hosted in {@link #videoSlot} below the footage table. */
    private VideoPlayerPanel videoPlayer;

    /** Created lazily when the user first opens a PDF script. */
    private PdfPageViewer pdfPageViewer;
    /** True while a PDF script is loaded — drives which viewer the controller talks to. */
    private boolean isPdfScript = false;

    private File footageFolder;
    private File scriptFile;
    private List<Clip> clips = new ArrayList<>();
    private List<Scene> scenes = new ArrayList<>();

    /** Strong reference required — JSObject.setMember holds the bridge weakly. */
    private ScriptViewBridge scriptBridge;

    @FXML
    private void initialize() {
        runButton.setDisable(true);
        setExportEnabled(false);
        statusLabel.setText("Ready");
        progressBar.setProgress(0);
        // On macOS this puts the menu bar into the system menu strip; on
        // other platforms JavaFX silently keeps it in-window.
        if (menuBar != null) {
            menuBar.setUseSystemMenuBar(true);
        }
        setupClipTable();
        wireThemeMenu();
        applyThemeToCurrentScene();
        setupDragAndDrop();
        showSetup();

        // Branded logo-boil loader at the top of the loading overlay.
        loadingAnimation = new LoadingAnimation();
        loadingAnimation.setVisible(false);
        loadingAnimation.setManaged(false);
        if (loadingOverlay != null) {
            loadingOverlay.getChildren().add(0, loadingAnimation);
        }

        // Scroll the script viewer to the selected row's scene.
        clipTable.getSelectionModel().selectedItemProperty().addListener((obs, oldVm, newVm) -> {
            if (newVm == null || newVm.sceneNumber() <= 0) {
                return;
            }
            scrollScriptTo(newVm.sceneNumber());
        });

        // Video preview is docked below the footage table (bottom-left of the
        // workspace). Collapsed (divider pushed to 1.0) until the user picks a
        // clip row; while open the user can drag the divider to resize it. The
        // debounce means only the selection the user settles on constructs a
        // MediaPlayer.
        videoPlayer = new VideoPlayerPanel();
        videoPlayer.setVisible(false);
        videoPlayer.setManaged(false);
        if (videoSlot != null) {
            videoSlot.getChildren().add(videoPlayer);
        }
        if (leftVerticalSplit != null) {
            leftVerticalSplit.setDividerPosition(0, 1.0);
        }
        clipTable.getSelectionModel().selectedItemProperty().addListener(
            (obs, oldVm, newVm) -> {
                if (newVm == null) {
                    videoLoadDebounce.stop();
                    videoPlayer.stop();
                    videoPlayer.setVisible(false);
                    videoPlayer.setManaged(false);
                    if (leftVerticalSplit != null) {
                        leftVerticalSplit.setDividerPosition(0, 1.0);
                        leftVerticalSplit.layout();
                    }
                    return;
                }
                if (oldVm == null && leftVerticalSplit != null) {
                    // Opening from collapsed — restore the default split.
                    // Re-selecting while open keeps the user's dragged size.
                    leftVerticalSplit.setDividerPosition(0, VIDEO_DIVIDER_OPEN);
                }
                videoPlayer.setVisible(true);
                videoPlayer.setManaged(true);
                if (leftVerticalSplit != null) {
                    leftVerticalSplit.layout();
                }
                videoLoadDebounce.setOnFinished(e -> videoPlayer.load(newVm.clip()));
                videoLoadDebounce.playFromStart();
            });

        // Re-install the Java-side bridge as `window.bintro` after every page
        // load — loadContent() wipes the JS global, so we re-attach on each
        // SUCCEEDED transition.
        scriptBridge = new ScriptViewBridge(clipTable);
        scriptWebView.getEngine().getLoadWorker().stateProperty().addListener((obs, oldS, newS) -> {
            if (newS == Worker.State.SUCCEEDED) {
                try {
                    JSObject window = (JSObject) scriptWebView.getEngine().executeScript("window");
                    window.setMember("bintro", scriptBridge);
                } catch (Exception e) {
                    System.err.println("MainController: failed to install JS bridge: " + e);
                }
            }
        });

        // When the stage appears, register a close-request hook so we can
        // tear down the lazy-render pool / open PDDocument cleanly.
        clipTable.sceneProperty().addListener((obs, oldScene, newScene) -> {
            if (newScene == null) {
                return;
            }
            newScene.windowProperty().addListener((wObs, oldWin, newWin) -> {
                if (newWin instanceof Stage stage) {
                    stage.addEventHandler(javafx.stage.WindowEvent.WINDOW_CLOSE_REQUEST,
                        ev -> disposeOnClose());
                }
            });
        });
    }

    /** Releases the lazy-renderer's threads / open PDDocument / video player. */
    private void disposeOnClose() {
        if (pdfPageViewer != null) {
            pdfPageViewer.dispose();
        }
        if (videoPlayer != null) {
            videoPlayer.dispose();
        }
    }

    // ─────────────────────────────────────────────────────────────
    //  View-state transitions: setup screen ↔ workspace ↔ overlay
    // ─────────────────────────────────────────────────────────────

    /** Shows the dedicated setup screen and hides the comparison workspace. */
    private void showSetup() {
        setNodeShown(setupPane, true);
        setNodeShown(loadingOverlay, false);
        setNodeShown(toolbar, false);
        if (workspaceSplit != null) {
            workspaceSplit.setVisible(false);
        }
        if (editInputsMenuItem != null) {
            editInputsMenuItem.setDisable(true);
        }
    }

    /** Reveals the comparison workspace (and toolbar), hiding the setup screen. */
    private void showWorkspace() {
        setNodeShown(setupPane, false);
        setNodeShown(toolbar, true);
        if (workspaceSplit != null) {
            workspaceSplit.setVisible(true);
        }
        if (editInputsMenuItem != null) {
            editInputsMenuItem.setDisable(false);
        }
    }

    /** Shows or hides the full-window loading overlay on top of the workspace. */
    private void setLoadingOverlayShown(boolean shown) {
        setNodeShown(loadingOverlay, shown);
        if (loadingAnimation != null) {
            if (shown) {
                loadingAnimation.start();
            } else {
                loadingAnimation.stop();
            }
        }
    }

    /**
     * Loads a footage folder + script into the setup screen (used when the
     * welcome screen reopens a recent project). Both load asynchronously and
     * leave the user on the setup screen, ready to Run.
     */
    public void loadProject(File footage, File script) {
        if (footage != null && footage.isDirectory()) {
            loadFootageFolder(footage);
        }
        if (script != null && script.isFile()) {
            loadScriptFile(script);
        }
    }

    /** View → Full Screen (and ⌘⇧F): toggles the host stage's full-screen mode. */
    @FXML
    private void onToggleFullScreen() {
        if (clipTable == null || clipTable.getScene() == null) {
            return;
        }
        if (clipTable.getScene().getWindow() instanceof Stage stage) {
            boolean entering = !stage.isFullScreen();
            stage.setFullScreenExitHint(
                "Press Esc or ⌘⇧F to exit full screen");
            stage.setFullScreen(entering);
        }
    }

    /** Help → Keyboard Shortcuts (and ⌘/): toggles the shortcuts overlay. */
    @FXML
    private void onShowShortcuts() {
        if (centerStack == null) {
            return;
        }
        if (shortcutsOverlay == null) {
            shortcutsOverlay = buildShortcutsOverlay();
            centerStack.getChildren().add(shortcutsOverlay);
        }
        boolean show = !shortcutsOverlay.isVisible();
        setNodeShown(shortcutsOverlay, show);
        if (show) {
            shortcutsOverlay.toFront();
        }
    }

    private StackPane buildShortcutsOverlay() {
        VBox card = new VBox(10);
        card.getStyleClass().add("bintro-shortcuts-card");
        card.setAlignment(Pos.CENTER_LEFT);
        card.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        card.setPadding(new Insets(24, 30, 24, 30));

        Label title = new Label("Keyboard Shortcuts");
        title.getStyleClass().add("bintro-shortcuts-title");
        card.getChildren().add(title);

        String[][] rows = {
            {"⌘⇧F", "Full screen"},
            {"⌘/", "This shortcuts panel"},
            {"⌘E", "Export to folder"},
            {"⌘1 – ⌘4", "Light / Dark / Navy / Forest theme"},
            {"Space", "Play / pause the video preview"},
            {"Esc", "Exit full screen · close this panel"},
        };
        for (String[] row : rows) {
            Label key = new Label(row[0]);
            key.getStyleClass().add("bintro-shortcuts-key");
            key.setMinWidth(96);
            Label desc = new Label(row[1]);
            desc.getStyleClass().add("bintro-shortcuts-desc");
            HBox line = new HBox(16, key, desc);
            line.setAlignment(Pos.CENTER_LEFT);
            card.getChildren().add(line);
        }

        Label hint = new Label("Click anywhere to dismiss");
        hint.getStyleClass().add("bintro-shortcuts-hint");
        card.getChildren().add(hint);

        StackPane overlay = new StackPane(card);
        overlay.getStyleClass().add("bintro-shortcuts-overlay");
        overlay.setOnMouseClicked(e -> setNodeShown(overlay, false));
        overlay.setVisible(false);
        overlay.setManaged(false);
        return overlay;
    }

    /**
     * Plays a brief, on-brand completion card over the workspace after a
     * successful run, then fades into it. A dark {@code #121214} field (cohesive
     * with the loading overlay) carries the Bintro logo mark, a "Done" headline,
     * the count summary, and a thin gold accent that draws in. Holds ~1.3 s.
     */
    private void showCompletionFlourish(int matchedClips, int matchedScenes) {
        if (centerStack == null) {
            return;
        }
        if (flourishOverlay == null) {
            flourishOverlay = new StackPane();
            flourishOverlay.getStyleClass().add("bintro-flourish-overlay");
            flourishOverlay.setMouseTransparent(true);
            centerStack.getChildren().add(flourishOverlay);
        }
        flourishOverlay.getChildren().clear();

        // Logo mark hero — reuse the loader poster (the settled brand look).
        ImageView logo = new ImageView();
        try (InputStream in = getClass().getResourceAsStream("/media/loading-poster.png")) {
            if (in != null) {
                logo.setImage(new Image(in));
            }
        } catch (Exception e) {
            System.err.println("MainController: completion logo unavailable: " + e);
        }
        logo.setPreserveRatio(true);
        logo.setFitWidth(120);
        logo.setFitHeight(120);

        Label headline = new Label("Done");
        headline.getStyleClass().add("bintro-flourish-headline");

        // Thin gold accent under the headline; draws in from the centre.
        Rectangle accent = new Rectangle(90, 2);
        accent.setArcWidth(2);
        accent.setArcHeight(2);
        accent.getStyleClass().add("bintro-flourish-accent");

        Label summary = new Label(matchedClips + (matchedClips == 1 ? " clip" : " clips")
            + " matched across " + matchedScenes
            + (matchedScenes == 1 ? " scene" : " scenes"));
        summary.getStyleClass().add("bintro-flourish-summary");

        VBox content = new VBox(14, logo, headline, accent, summary);
        content.setAlignment(Pos.CENTER);
        flourishOverlay.getChildren().add(content);

        setNodeShown(flourishOverlay, true);
        flourishOverlay.toFront();

        // Card scales + fades in; the gold accent then draws in from centre.
        content.setOpacity(0);
        content.setScaleX(0.85);
        content.setScaleY(0.85);
        accent.setScaleX(0);

        ScaleTransition pop = new ScaleTransition(Duration.millis(380), content);
        pop.setFromX(0.85);
        pop.setFromY(0.85);
        pop.setToX(1.0);
        pop.setToY(1.0);
        pop.setInterpolator(Interpolator.EASE_OUT);

        FadeTransition fadeIn = new FadeTransition(Duration.millis(300), content);
        fadeIn.setFromValue(0);
        fadeIn.setToValue(1);

        ScaleTransition drawAccent = new ScaleTransition(Duration.millis(420), accent);
        drawAccent.setFromX(0);
        drawAccent.setToX(1);
        drawAccent.setInterpolator(Interpolator.EASE_OUT);
        drawAccent.setDelay(Duration.millis(260));

        PauseTransition hold = new PauseTransition(Duration.millis(1300));

        FadeTransition fadeOut = new FadeTransition(Duration.millis(420), flourishOverlay);
        fadeOut.setFromValue(1);
        fadeOut.setToValue(0);

        pop.play();
        fadeIn.play();
        drawAccent.play();
        SequentialTransition seq = new SequentialTransition(hold, fadeOut);
        seq.setOnFinished(e -> {
            setNodeShown(flourishOverlay, false);
            flourishOverlay.setOpacity(1);
        });
        seq.play();
    }

    private static void setNodeShown(javafx.scene.Node node, boolean shown) {
        if (node != null) {
            node.setVisible(shown);
            node.setManaged(shown);
        }
    }

    /** Menu hook: return to the setup screen to change footage / script. */
    @FXML
    private void onShowSetup() {
        if (analysisTask != null && analysisTask.isRunning()) {
            return;
        }
        showSetup();
    }

    private void setupClipTable() {
        clipCol.setCellValueFactory(c -> c.getValue().filenameProperty());

        transcriptCol.setCellValueFactory(c -> c.getValue().transcriptProperty());
        transcriptCol.setCellFactory(col -> new TableCell<>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                } else {
                    setText(item.length() > 80 ? item.substring(0, 80) + "…" : item);
                }
            }
        });

        typeCol.setCellValueFactory(c -> c.getValue().matchTypeProperty());
        typeCol.setCellFactory(col -> new TableCell<>() {
            @Override
            protected void updateItem(MatchType item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                } else {
                    setText(item == MatchType.VISUAL ? "Visual" : "Dialogue");
                }
            }
        });

        sceneNumberCol.setCellValueFactory(c -> c.getValue().sceneNumberProperty().asObject());
        sceneNumberCol.setCellFactory(TextFieldTableCell.forTableColumn(new IntegerStringConverter()));
        sceneNumberCol.setOnEditCommit(ev -> {
            Integer v = ev.getNewValue();
            ev.getRowValue().sceneNumberProperty().set(v == null ? 0 : v);
            refreshExportNames();
            refreshScriptView();
        });

        // Editable export name. The cell italicises the value until the user
        // edits it; committing an edit flips the customised flag on the VM
        // so subsequent refreshes don't clobber it.
        exportNameCol.setCellValueFactory(c -> c.getValue().exportNameProperty());
        exportNameCol.setCellFactory(col ->
            new TextFieldTableCell<ClipMatchViewModel, String>(
                new javafx.util.converter.DefaultStringConverter()) {
                @Override
                public void updateItem(String item, boolean empty) {
                    super.updateItem(item, empty);
                    if (empty || getTableRow() == null) {
                        setStyle("");
                        return;
                    }
                    ClipMatchViewModel vm = getTableRow().getItem();
                    setStyle(vm != null && vm.isExportNameCustomized()
                        ? ""
                        : "-fx-font-style: italic;");
                }
            });
        exportNameCol.setOnEditCommit(ev -> {
            String newName = ev.getNewValue();
            ev.getRowValue().setExportNameByUser(newName == null ? "" : newName);
        });

        sceneHeadingCol.setCellValueFactory(c -> c.getValue().sceneHeadingProperty());
        sceneHeadingCol.setCellFactory(col -> new TableCell<>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                    setStyle("");
                } else {
                    setText(item);
                    setStyle(ClipMatchViewModel.UNKNOWN.equals(item) ? "-fx-text-fill: red;" : "");
                }
            }
        });
    }

    @FXML
    private void onSelectFootage() {
        DirectoryChooser chooser = new DirectoryChooser();
        chooser.setTitle("Select Footage Folder");
        File chosen = chooser.showDialog(selectFootageButton.getScene().getWindow());
        if (chosen == null) {
            return;
        }
        loadFootageFolder(chosen);
    }

    /**
     * Sets {@code folder} as the footage source and scans it into the clip
     * table on a background thread — FFmpeg-probing dozens of clips would
     * otherwise freeze the window. Shared by the toolbar button and window
     * drag-and-drop.
     */
    private void loadFootageFolder(File folder) {
        footageFolder = folder;
        statusLabel.setText("Scanning footage…");
        selectFootageButton.setDisable(true);
        runButton.setDisable(true);

        Task<ScanResult> task = new Task<>() {
            @Override
            protected ScanResult call() {
                return new MediaScanner().scan(folder, (current, total) ->
                    Platform.runLater(() -> statusLabel.setText(
                        "Probing clip " + current + " of " + total + "…")));
            }
        };
        task.setOnSucceeded(ev -> {
            selectFootageButton.setDisable(false);
            ScanResult result = task.getValue();
            clips = result.clips();
            rebuildClipTableFromScan();
            String skippedNote = result.skipped() > 0
                ? " (" + result.skipped() + " skipped — see Transcript log)"
                : "";
            statusLabel.setText("Loaded " + clips.size() + " clip(s) from "
                + folder.getName() + skippedNote + ".");
            if (result.skipped() > 0) {
                StringBuilder sb = new StringBuilder(
                    "Skipped while scanning " + folder.getName() + ":\n");
                for (String detail : result.skippedDetails()) {
                    sb.append("  ").append(detail).append('\n');
                }
                sb.append('\n');
                appendTranscriptLog(sb.toString());
            }
            // Selecting new footage invalidates any previous analysis.
            setExportEnabled(false);
            updateRunEnabled();
            updateWindowTitle();
            updateCountsAndPath();
        });
        task.setOnFailed(ev -> {
            selectFootageButton.setDisable(false);
            Throwable t = task.getException();
            statusLabel.setText("Failed to scan footage: "
                + (t != null ? t.getMessage() : "unknown error"));
            if (t != null) {
                t.printStackTrace();
            }
            updateRunEnabled();
        });

        Thread worker = new Thread(task, "bintro-footage-scan");
        worker.setDaemon(true);
        worker.start();
    }

    @FXML
    private void onSelectScript() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Select Screenplay");
        chooser.getExtensionFilters().add(
            new FileChooser.ExtensionFilter("Screenplay", "*.pdf", "*.fdx")
        );
        File chosen = chooser.showOpenDialog(selectScriptButton.getScene().getWindow());
        if (chosen == null) {
            return;
        }
        loadScriptFile(chosen);
    }

    /**
     * Parses {@code file} as the screenplay on a background thread (PDFBox
     * extraction on a long script freezes the window otherwise), then primes
     * the scene list and script viewer. Shared by the toolbar button and
     * window drag-and-drop.
     */
    private void loadScriptFile(File file) {
        statusLabel.setText("Parsing script…");
        selectScriptButton.setDisable(true);
        runButton.setDisable(true);

        Task<List<Scene>> task = new Task<>() {
            @Override
            protected List<Scene> call() throws Exception {
                return new ScriptParser().parse(file);
            }
        };
        task.setOnSucceeded(ev -> {
            selectScriptButton.setDisable(false);
            scenes = task.getValue();
            scriptFile = file;
            sceneList.setItems(FXCollections.observableArrayList(
                scenes.stream().map(s -> s.sceneNumber() + ". " + cleanHeading(s)).toList()
            ));
            // Pick the right viewer for the file format and prime it with no
            // highlights — clips haven't been matched yet.
            boolean pdf = file.getName().toLowerCase().endsWith(".pdf");
            isPdfScript = pdf;
            if (pdf) {
                showPdfViewer();
                loadPdfInBackground(file);
                buildPositionIndexInBackground(file);
            } else {
                showWebView();
                scriptWebView.getEngine().loadContent(
                    ScriptRenderer.render(scenes, Map.of()), "text/html");
            }
            // Rebuild table so new VMs reference the freshly loaded scenes for heading lookup.
            rebuildClipTableFromScan();
            statusLabel.setText("Loaded " + scenes.size() + " scene(s) from " + file.getName() + ".");
            // Selecting a new script invalidates any previous analysis.
            setExportEnabled(false);
            updateRunEnabled();
            updateWindowTitle();
            updateCountsAndPath();
        });
        task.setOnFailed(ev -> {
            selectScriptButton.setDisable(false);
            Throwable t = task.getException();
            statusLabel.setText("Failed to parse script: "
                + (t != null ? t.getMessage() : "unknown error"));
            if (t != null) {
                t.printStackTrace();
            }
            updateRunEnabled();
        });

        Thread worker = new Thread(task, "bintro-script-parse");
        worker.setDaemon(true);
        worker.start();
    }

    /**
     * Lets the user drop a footage folder and/or a {@code .pdf}/{@code .fdx}
     * script onto the window instead of using the toolbar buttons. A single
     * drop may carry both: the first directory becomes the footage source
     * and the first script file becomes the screenplay.
     */
    private void setupDragAndDrop() {
        if (mainRoot == null) {
            return;
        }
        mainRoot.setOnDragOver(event -> {
            Dragboard db = event.getDragboard();
            if (db.hasFiles()) {
                boolean acceptable = db.getFiles().stream().anyMatch(f ->
                    f.isDirectory() || isScriptFile(f));
                if (acceptable) {
                    event.acceptTransferModes(TransferMode.COPY);
                }
            }
            event.consume();
        });

        mainRoot.setOnDragEntered(event -> {
            if (event.getDragboard().hasFiles()) {
                mainRoot.setStyle("-fx-border-color: #4a8fd4; -fx-border-width: 2;");
            }
            event.consume();
        });

        mainRoot.setOnDragExited(event -> {
            mainRoot.setStyle("");
            event.consume();
        });

        mainRoot.setOnDragDropped(event -> {
            mainRoot.setStyle("");
            Dragboard db = event.getDragboard();
            boolean success = false;
            if (db.hasFiles()) {
                File droppedFolder = null;
                File droppedScript = null;
                for (File f : db.getFiles()) {
                    if (droppedFolder == null && f.isDirectory()) {
                        droppedFolder = f;
                    } else if (droppedScript == null && isScriptFile(f)) {
                        droppedScript = f;
                    }
                }
                if (droppedFolder != null) {
                    loadFootageFolder(droppedFolder);
                    success = true;
                }
                if (droppedScript != null) {
                    loadScriptFile(droppedScript);
                    success = true;
                }
            }
            event.setDropCompleted(success);
            event.consume();
        });
    }

    private static boolean isScriptFile(File f) {
        String name = f.getName().toLowerCase();
        return f.isFile() && (name.endsWith(".pdf") || name.endsWith(".fdx"));
    }

    /** Resets the clip table to placeholder VMs (no transcript, scene 0) using current state. */
    private void rebuildClipTableFromScan() {
        clipTable.setItems(FXCollections.observableArrayList(
            clips.stream().map(c -> new ClipMatchViewModel(c, "", 0, scenes)).toList()
        ));
        // If we're reopening a saved project, restore its scene assignments
        // once both footage and script are loaded.
        applyPendingRestoreIfReady();
    }

    /**
     * Opens a saved {@code .bintro} project: loads its footage + script and
     * restores the saved scene assignments onto the table without re-running
     * analysis. Missing paths degrade to a friendly status message.
     */
    public void openProject(ProjectFile project) {
        File footage = project.footageFile();
        File script = project.scriptFile();
        boolean footageOk = footage != null && footage.isDirectory();
        boolean scriptOk = script != null && script.isFile();
        if (footageOk && scriptOk) {
            pendingRestore = project.matches();
            loadFootageFolder(footage);
            loadScriptFile(script);
        } else if (footageOk || scriptOk) {
            if (footageOk) {
                loadFootageFolder(footage);
            }
            if (scriptOk) {
                loadScriptFile(script);
            }
            statusLabel.setText("Some files in \"" + project.name()
                + "\" are missing — opened what was found.");
        } else {
            statusLabel.setText("Can't open \"" + project.name()
                + "\" — its footage and script no longer exist.");
        }
    }

    /**
     * Applies {@link #pendingRestore} once both footage rows and scenes are
     * present, matching saved rows to table rows by filename. Custom export
     * names (those differing from the auto-computed base) are preserved.
     */
    private void applyPendingRestoreIfReady() {
        if (pendingRestore == null || clips.isEmpty() || scenes.isEmpty()) {
            return;
        }
        Map<String, ProjectFile.Match> byName = new java.util.HashMap<>();
        for (ProjectFile.Match m : pendingRestore) {
            byName.put(m.filename(), m);
        }
        int restored = 0;
        for (ClipMatchViewModel vm : clipTable.getItems()) {
            ProjectFile.Match m = byName.get(vm.getFilename());
            if (m != null) {
                vm.sceneNumberProperty().set(m.sceneNumber());
                restored++;
            }
        }
        // Compute default export names for the restored scene numbers, then
        // override only where the saved name differs (i.e. was customised).
        refreshExportNames();
        for (ClipMatchViewModel vm : clipTable.getItems()) {
            ProjectFile.Match m = byName.get(vm.getFilename());
            if (m != null && m.exportName() != null && !m.exportName().isBlank()
                && !m.exportName().equals(vm.getExportName())) {
                vm.setExportNameByUser(m.exportName());
            }
        }
        pendingRestore = null;
        refreshScriptView();
        setExportEnabled(!clipTable.getItems().isEmpty());
        showWorkspace();
        statusLabel.setText("Opened project — " + restored
            + (restored == 1 ? " match" : " matches") + " restored.");
    }

    private void updateRunEnabled() {
        boolean notReady = footageFolder == null || scriptFile == null
            || clips.isEmpty() || scenes.isEmpty();
        runButton.setDisable(notReady);
        if (setupRunButton != null) {
            setupRunButton.setDisable(notReady);
        }
        // Save Project shares Run's readiness rule — needs footage + script.
        if (saveProjectMenuItem != null) {
            saveProjectMenuItem.setDisable(notReady);
        }
    }

    /**
     * Reflects the currently loaded footage / script in the setup screen's two
     * drop zones — filling in the status line and flagging a zone "loaded" so
     * it can highlight.
     */
    private void updateSetupZones() {
        if (footageZoneStatus != null) {
            boolean loaded = footageFolder != null && !clips.isEmpty();
            footageZoneStatus.setText(loaded
                ? footageFolder.getName() + " · " + clips.size()
                    + (clips.size() == 1 ? " clip" : " clips")
                : "");
            setZoneLoaded(footageZone, loaded);
        }
        if (scriptZoneStatus != null) {
            boolean loaded = scriptFile != null && !scenes.isEmpty();
            scriptZoneStatus.setText(loaded
                ? scriptFile.getName() + " · " + scenes.size()
                    + (scenes.size() == 1 ? " scene" : " scenes")
                : "");
            setZoneLoaded(scriptZone, loaded);
        }
    }

    private static void setZoneLoaded(VBox zone, boolean loaded) {
        if (zone == null) {
            return;
        }
        zone.getStyleClass().remove("bintro-drop-zone-loaded");
        if (loaded) {
            zone.getStyleClass().add("bintro-drop-zone-loaded");
        }
    }

    /**
     * Phase 1: transcribe + match every clip, publishing each row to the
     * review table as it completes so the user can start reviewing while
     * later clips are still processing. Cancellable via the toolbar
     * Cancel button — completed rows survive a cancel.
     */
    @FXML
    private void onRun() {
        if (analysisTask != null && analysisTask.isRunning()) {
            return; // belt-and-braces — the Run button is disabled mid-run
        }
        // Whisper preflight: fail the run once, up front, instead of
        // letting every clip fail identically.
        String whisperProblem = Transcriber.preflightProblem();
        if (whisperProblem != null) {
            statusLabel.setText("Cannot run: " + whisperProblem);
            if (setupStatusLabel != null) {
                setupStatusLabel.setText("Cannot run: " + whisperProblem);
            }
            return;
        }

        // Remember this footage+script pair as a recent project.
        RecentProjects.record(footageFolder, scriptFile);

        // Leave the setup screen (if we're still on it) and cover the
        // workspace with the loading overlay until analysis finishes.
        showWorkspace();
        setLoadingOverlayShown(true);
        if (setupRunButton != null) {
            setupRunButton.setDisable(true);
        }
        overlayProgressBar.setProgress(0);
        overlayStatusLabel.setText("Checking AI backend…");

        runButton.setDisable(true);
        setExportEnabled(false);
        setCancelVisible(true);
        progressBar.setProgress(0);
        transcriptLog.clear();
        // Bring the live transcript into view for the run. One-shot — the
        // user can switch tabs afterwards without being yanked back.
        if (rightTabPane != null && transcriptTab != null) {
            rightTabPane.getSelectionModel().select(transcriptTab);
        }
        // Placeholder rows go away; real rows stream in as clips finish.
        clipTable.getItems().clear();
        statusLabel.setText("Checking AI backend…");

        final List<Clip> clipsSnapshot = List.copyOf(clips);
        final List<Scene> scenesSnapshot = List.copyOf(scenes);

        Task<Void> task = new Task<>() {
            @Override
            protected Void call() {
                Transcriber transcriber = new Transcriber();
                SceneMatcher dialogueMatcher = new SceneMatcher();
                VisualMatcher visualMatcher = new VisualMatcher();
                int total = clipsSnapshot.size();

                // One cheap probe instead of a connection timeout per clip.
                boolean backendUp = BackendProbe.isReachable();
                if (!backendUp) {
                    publish("AI backend offline — using keyword matching "
                        + "(visual clips will be Unmatched).", 0);
                    appendTranscriptLog("AI backend offline — using keyword "
                        + "matching (visual clips will be Unmatched).\n\n");
                }

                for (int i = 0; i < total; i++) {
                    if (isCancelled()) {
                        return null;
                    }
                    Clip clip = clipsSnapshot.get(i);
                    int idx = i + 1;
                    boolean cachedTranscript = transcriber.isCached(clip);
                    publish("Transcribing " + clip.filename() + " (" + idx + " of " + total + ")…",
                        (double) i / total);

                    // 1. Transcribe — failure isn't fatal; we'll route the
                    //    clip through VisualMatcher instead.
                    String transcript = "";
                    boolean transcriptionFailed = false;
                    try {
                        transcript = transcriber.transcribe(clip);
                        appendTranscriptLog("[" + clip.filename() + "]"
                            + (cachedTranscript ? " (cached transcript)" : "")
                            + "\n" + transcript + "\n\n");
                    } catch (Exception e) {
                        if (isCancelled()) {
                            return null; // interrupt-induced failure, not a real one
                        }
                        transcriptionFailed = true;
                        publish("Transcription failed for " + clip.filename() + ": " + e.getMessage(),
                            (double) idx / total);
                        appendTranscriptLog("[" + clip.filename() + "] — transcription failed: "
                            + e.getMessage() + "\n\n");
                    }

                    // 2. Choose matcher. Anything with <5 stripped words gets
                    //    the visual path — covers B-roll, plates, insert shots
                    //    and any clip whisper couldn't make sense of.
                    boolean useVisual = transcriptionFailed || !hasUsableTranscript(transcript);
                    MatchType matchType = useVisual ? MatchType.VISUAL : MatchType.DIALOGUE;

                    MatchResult result;
                    try {
                        if (useVisual) {
                            if (backendUp) {
                                publish("Visually analysing " + clip.filename()
                                        + " (" + idx + " of " + total + ")…",
                                    (double) i / total + 0.5 / total);
                                result = visualMatcher.match(clip, scenesSnapshot);
                            } else {
                                // Backend down: no frame extraction, no HTTP —
                                // straight to Unmatched.
                                result = new MatchResult(0, 0.0);
                            }
                        } else {
                            publish("Matching " + clip.filename() + " (" + idx + " of " + total + ")…",
                                (double) i / total + 0.5 / total);
                            result = dialogueMatcher.match(clip, transcript, scenesSnapshot, backendUp);
                        }
                    } catch (Exception e) {
                        publish("Match failed for " + clip.filename() + ": " + e.getMessage(),
                            (double) idx / total);
                        result = new MatchResult(0, 0.0);
                    }
                    if (isCancelled()) {
                        return null;
                    }

                    // 3. Publish the finished row immediately.
                    final ClipMatchViewModel vm = new ClipMatchViewModel(clip, transcript,
                        result.sceneNumber(), scenesSnapshot, matchType);
                    final int rowsDone = idx;
                    Platform.runLater(() -> {
                        clipTable.getItems().add(vm);
                        refreshExportNames();
                        refreshScriptViewThrottled(rowsDone, total);
                    });
                    publish(clip.filename() + " → "
                            + (result.sceneNumber() > 0 ? "Scene " + result.sceneNumber() : "Unmatched")
                            + (useVisual ? " (visual)" : ""),
                        (double) idx / total);
                }
                publish("Analysis complete. Review matches, then click Export.", 1.0);
                return null;
            }

            private void publish(String status, double progress) {
                Platform.runLater(() -> {
                    if (isCancelled()) {
                        return; // don't clobber the "cancelled" status
                    }
                    statusLabel.setText(status);
                    progressBar.setProgress(progress);
                    overlayStatusLabel.setText(status);
                    overlayProgressBar.setProgress(progress);
                });
            }
        };

        task.setOnSucceeded(ev -> finishRun(null, clipsSnapshot.size()));
        task.setOnCancelled(ev -> finishRun("cancelled", clipsSnapshot.size()));
        task.setOnFailed(ev -> {
            Throwable t = task.getException();
            if (t != null) {
                t.printStackTrace();
            }
            finishRun("failed: " + (t != null ? t.getMessage() : "unknown error"),
                clipsSnapshot.size());
        });

        analysisTask = task;
        Thread worker = new Thread(task, "bintro-analysis");
        worker.setDaemon(true);
        worker.start();
    }

    @FXML
    private void onCancelRun() {
        if (analysisTask != null) {
            analysisTask.cancel(); // interrupts the worker → kills whisper
        }
    }

    /**
     * Common end-of-run UI reset for success / cancel / failure. Rows
     * already published stay in the table; Export is enabled whenever
     * there's anything to export.
     */
    private void finishRun(String problem, int totalClips) {
        // Reveal the comparison workspace by dropping the loading overlay.
        setLoadingOverlayShown(false);
        runButton.setDisable(false);
        if (setupRunButton != null) {
            setupRunButton.setDisable(false);
        }
        setCancelVisible(false);
        int done = clipTable.getItems().size();
        setExportEnabled(!clipTable.getItems().isEmpty());
        refreshExportNames();
        refreshScriptView();
        if ("cancelled".equals(problem)) {
            statusLabel.setText("Analysis cancelled — " + done + " of "
                + totalClips + " clips processed.");
            progressBar.setProgress(0);
        } else if (problem != null) {
            statusLabel.setText("Analysis " + problem);
            progressBar.setProgress(0);
        } else {
            // Success — celebrate with a brief flourish.
            int matchedClips = (int) clipTable.getItems().stream()
                .filter(vm -> vm.sceneNumber() > 0)
                .count();
            int matchedScenes = (int) clipTable.getItems().stream()
                .filter(vm -> vm.sceneNumber() > 0)
                .map(ClipMatchViewModel::sceneNumber)
                .distinct()
                .count();
            if (matchedClips > 0) {
                showCompletionFlourish(matchedClips, matchedScenes);
            }
        }
    }

    private void setCancelVisible(boolean visible) {
        if (cancelButton != null) {
            cancelButton.setVisible(visible);
            cancelButton.setManaged(visible);
        }
    }

    /**
     * Toggles both export entry points together — toolbar button and
     * File → Export menu item — so a run or an in-flight export can't be
     * double-triggered from the menu while the button is disabled.
     */
    private void setExportEnabled(boolean enabled) {
        exportButton.setDisable(!enabled);
        if (exportMenuItem != null) {
            exportMenuItem.setDisable(!enabled);
        }
    }

    /**
     * Refreshes the script viewer as rows stream in. PDF gutter bars are
     * cheap — every row. FDX reloads the whole WebView document, so only
     * every 3rd row (and the final one) to avoid visible flicker.
     */
    private void refreshScriptViewThrottled(int rowsDone, int total) {
        if (isPdfScript || rowsDone == total || rowsDone % 3 == 0) {
            refreshScriptView();
        }
    }

    /** Phase 2: read scene numbers out of the table (user may have edited some) and export. */
    @FXML
    private void onExport() {
        if (clipTable.getItems().isEmpty()) {
            statusLabel.setText("Nothing to export — run analysis first.");
            return;
        }
        if (footageFolder == null) {
            statusLabel.setText("Footage folder is not set.");
            return;
        }

        // Destination is user-chosen, remembered for the session so a
        // re-export after corrections doesn't re-ask. Everything lands in a
        // Bintro_Output subfolder so a careless pick can't scatter scene
        // folders across someone's Desktop.
        if (exportDestination == null || !exportDestination.isDirectory()) {
            DirectoryChooser chooser = new DirectoryChooser();
            chooser.setTitle("Choose Export Destination");
            File parent = footageFolder.getParentFile();
            if (parent != null && parent.isDirectory()) {
                chooser.setInitialDirectory(parent);
            }
            File chosen = chooser.showDialog(exportButton.getScene().getWindow());
            if (chosen == null) {
                statusLabel.setText("Export cancelled — no destination chosen.");
                return;
            }
            exportDestination = chosen;
        }

        final List<ClipMatch> matches = clipTable.getItems().stream()
            .map(vm -> new ClipMatch(vm.clip(), vm.sceneNumber(),
                vm.isExportNameCustomized() && vm.getExportName() != null
                    && !vm.getExportName().isBlank()
                    ? vm.getExportName()
                    : null))
            .toList();
        final List<Scene> scenesSnapshot = List.copyOf(scenes);
        final File outputDir = new File(exportDestination, "Bintro_Output");

        runButton.setDisable(true);
        setExportEnabled(false);
        statusLabel.setText("Exporting to " + outputDir.getAbsolutePath() + "…");
        progressBar.setProgress(0);

        Task<File> task = new Task<>() {
            @Override
            protected File call() throws Exception {
                new Exporter().export(matches, scenesSnapshot, outputDir,
                    (done, total, filename) -> Platform.runLater(() -> {
                        statusLabel.setText("Copying " + filename
                            + " (" + done + " of " + total + ")…");
                        progressBar.setProgress((double) done / total);
                    }));
                return outputDir;
            }
        };

        task.setOnSucceeded(ev -> {
            runButton.setDisable(false);
            setExportEnabled(true);
            progressBar.setProgress(1.0);
            File out = task.getValue();
            statusLabel.setText("Export complete: " + out.getAbsolutePath());
            Alert alert = new Alert(Alert.AlertType.INFORMATION);
            alert.setTitle("Export complete");
            alert.setHeaderText("Export complete");
            alert.setContentText("Output: " + out.getAbsolutePath());
            ButtonType openFolder = new ButtonType("Open Folder");
            alert.getButtonTypes().setAll(openFolder, ButtonType.OK);
            var pressed = alert.showAndWait();
            if (pressed.isPresent() && pressed.get() == openFolder) {
                try {
                    if (java.awt.Desktop.isDesktopSupported()) {
                        java.awt.Desktop.getDesktop().open(out);
                    }
                } catch (Exception e) {
                    // Non-fatal — the path is already in the status bar.
                    System.err.println("MainController: failed to open output folder: " + e);
                }
            }
        });
        task.setOnFailed(ev -> {
            runButton.setDisable(false);
            setExportEnabled(true);
            progressBar.setProgress(0);
            Throwable t = task.getException();
            statusLabel.setText("Export failed: " + (t != null ? t.getMessage() : "unknown error"));
            if (t != null) {
                t.printStackTrace();
            }
        });

        Thread worker = new Thread(task, "bintro-export");
        worker.setDaemon(true);
        worker.start();
    }

    private void appendTranscriptLog(String entry) {
        Platform.runLater(() -> {
            transcriptLog.appendText(entry);
            transcriptLog.setScrollTop(Double.MAX_VALUE);
        });
    }

    /**
     * Walks the clip table in display order and assigns each row the computed
     * export base ({@code 01_001}, {@code Unmatched_001}, …). Rows the user
     * has customised keep their typed name. Re-run after Phase 1 succeeds
     * and after any scene-number edit so the column reflects the current
     * grouping.
     */
    private void refreshExportNames() {
        java.util.Map<Integer, Integer> counterByScene = new java.util.HashMap<>();
        for (ClipMatchViewModel vm : clipTable.getItems()) {
            int sceneNumber = vm.sceneNumber();
            int counter = counterByScene.merge(sceneNumber, 1, Integer::sum);
            // merge returns the new value, so the first call returns 1.
            vm.setExportNameComputed(
                com.bintro.export.Exporter.computeBase(sceneNumber, counter));
        }
        // Nudge the column to repaint italics/normal style for cells whose
        // VM customised flag may have changed via an edit elsewhere.
        clipTable.refresh();
    }

    /**
     * Rebuilds and reloads the script-viewer HTML, grouping the current table's
     * VMs by scene number for gutter-bar placement. Safe to call before a script
     * is loaded — the empty scene list yields an empty document. Skips VMs with
     * no scene assigned.
     */
    private void refreshScriptView() {
        if (scenes == null || scenes.isEmpty()) {
            return;
        }
        Map<Integer, List<ClipMatchViewModel>> byScene = clipTable.getItems().stream()
            .filter(vm -> vm.sceneNumber() > 0)
            .collect(Collectors.groupingBy(ClipMatchViewModel::sceneNumber));
        if (isPdfScript && pdfPageViewer != null) {
            pdfPageViewer.updateGutterBars(scenes, byScene);
        } else {
            // loadContent resets the WebView scroll position — capture it
            // and restore once the fresh document finishes loading, so a
            // scene-number edit doesn't bounce the script back to the top.
            double scrollY = -1;
            try {
                Object y = scriptWebView.getEngine().executeScript("window.scrollY");
                if (y instanceof Number n) {
                    scrollY = n.doubleValue();
                }
            } catch (Exception ignored) {
                // No document yet / JS unavailable — degrade to a plain reload.
            }
            if (scrollY > 0) {
                final double restoreY = scrollY;
                var workerState = scriptWebView.getEngine().getLoadWorker().stateProperty();
                javafx.beans.value.ChangeListener<Worker.State> restore =
                    new javafx.beans.value.ChangeListener<>() {
                        @Override
                        public void changed(
                                javafx.beans.value.ObservableValue<? extends Worker.State> o,
                                Worker.State oldS, Worker.State newS) {
                            if (newS == Worker.State.SUCCEEDED) {
                                try {
                                    scriptWebView.getEngine().executeScript(
                                        "window.scrollTo(0, " + restoreY + ");");
                                } catch (Exception ignored) {
                                    // Non-fatal — worst case the view is at the top.
                                }
                                workerState.removeListener(this);
                            }
                        }
                    };
                workerState.addListener(restore);
            }
            scriptWebView.getEngine().loadContent(
                ScriptRenderer.render(scenes, byScene), "text/html");
        }
    }

    /**
     * Lazily creates the PDF viewer (and wires its click-to-select callback)
     * the first time a PDF script is loaded, then makes it the active viewer
     * inside the script-tab StackPane.
     */
    private void showPdfViewer() {
        if (pdfPageViewer == null) {
            pdfPageViewer = new PdfPageViewer();
            pdfPageViewer.setOnClipSelected(filename -> {
                if (filename == null) {
                    return;
                }
                for (ClipMatchViewModel vm : clipTable.getItems()) {
                    if (filename.equals(vm.getFilename())) {
                        clipTable.getSelectionModel().select(vm);
                        clipTable.scrollTo(vm);
                        return;
                    }
                }
            });
            scriptStack.getChildren().add(pdfPageViewer);
        }
        pdfPageViewer.setVisible(true);
        pdfPageViewer.setManaged(true);
        scriptWebView.setVisible(false);
        scriptWebView.setManaged(false);
    }

    private void showWebView() {
        if (pdfPageViewer != null) {
            pdfPageViewer.setVisible(false);
            pdfPageViewer.setManaged(false);
        }
        scriptWebView.setVisible(true);
        scriptWebView.setManaged(true);
    }

    /**
     * Renders the PDF on a background thread to avoid stalling the UI on long
     * scripts. The viewer marshals scene-graph mutations back to the FX thread
     * itself, so this Task only needs to call {@code loadPdf} and report status.
     */
    private void loadPdfInBackground(File pdfFile) {
        statusLabel.setText("Rendering PDF…");
        Task<Void> task = new Task<>() {
            @Override
            protected Void call() throws Exception {
                pdfPageViewer.loadPdf(pdfFile);
                return null;
            }
        };
        task.setOnSucceeded(ev ->
            statusLabel.setText("Loaded " + scenes.size() + " scene(s) from "
                + pdfFile.getName() + "."));
        task.setOnFailed(ev -> {
            Throwable t = task.getException();
            statusLabel.setText("Failed to render PDF: "
                + (t != null ? t.getMessage() : "unknown error"));
            if (t != null) {
                t.printStackTrace();
            }
        });
        Thread worker = new Thread(task, "bintro-pdf-render");
        worker.setDaemon(true);
        worker.start();
    }

    /**
     * Indexes scene + dialogue positions on a background thread so the gutter
     * bars can use pixel-accurate placement when ready. If indexing fails the
     * viewer just keeps the heuristic placement — the app stays functional.
     */
    private void buildPositionIndexInBackground(File pdfFile) {
        final List<Scene> scenesSnapshot = List.copyOf(scenes);
        Task<ScenePositionIndex> indexTask = new Task<>() {
            @Override
            protected ScenePositionIndex call() throws Exception {
                return ScenePositionIndex.build(pdfFile, scenesSnapshot);
            }
        };
        indexTask.setOnSucceeded(ev -> {
            if (pdfPageViewer != null) {
                pdfPageViewer.setPositionIndex(indexTask.getValue());
                // If the user already ran Phase 1 before indexing finished,
                // re-draw bars now using the fresh positions.
                if (!clipTable.getItems().isEmpty()) {
                    refreshScriptView();
                }
                statusLabel.setText("Script indexed.");
            }
        });
        indexTask.setOnFailed(ev -> {
            Throwable t = indexTask.getException();
            System.err.println("MainController: position indexing failed: "
                + (t != null ? t.getMessage() : "unknown error"));
            if (t != null) {
                t.printStackTrace();
            }
            // Intentionally don't surface this to the user — heuristic
            // gutter placement still works.
        });
        Thread worker = new Thread(indexTask, "pdf-indexer");
        worker.setDaemon(true);
        worker.start();
    }

    /**
     * Refreshes the host {@code Stage}'s title to reflect the currently loaded
     * footage folder + script. No-op until the scene is attached to a window.
     */
    private void updateWindowTitle() {
        if (clipTable == null || clipTable.getScene() == null) {
            return;
        }
        Stage stage = (Stage) clipTable.getScene().getWindow();
        if (stage == null) {
            return;
        }
        StringBuilder title = new StringBuilder("Bintro");
        if (footageFolder != null) {
            title.append(" — ").append(footageFolder.getName());
            if (scriptFile != null) {
                title.append(" / ").append(scriptFile.getName());
            }
        }
        stage.setTitle(title.toString());
    }

    /**
     * Updates the toolbar count badge, the footage-panel count, and the
     * status-bar path label so they reflect whatever footage + script are
     * currently loaded. Empty strings when nothing is loaded yet.
     */
    private void updateCountsAndPath() {
        int clipsN = clips == null ? 0 : clips.size();
        int scenesN = scenes == null ? 0 : scenes.size();
        if (countBadge != null) {
            countBadge.setText(clipsN == 0 && scenesN == 0
                ? ""
                : clipsN + " clips · " + scenesN + " scenes");
        }
        if (footageCountLabel != null) {
            footageCountLabel.setText(clipsN == 0
                ? ""
                : clipsN + (clipsN == 1 ? " clip" : " clips"));
        }
        if (pathLabel != null) {
            StringBuilder p = new StringBuilder();
            if (footageFolder != null) {
                p.append(footageFolder.getName());
                if (scriptFile != null) {
                    p.append(" / ").append(scriptFile.getName());
                }
            }
            pathLabel.setText(p.toString());
        }
        updateSetupZones();
    }

    /**
     * Builds the Theme menu's {@link javafx.scene.control.ToggleGroup}
     * programmatically (instead of in FXML via {@code <fx:define>}) because
     * the macOS system-menu adapter chokes on the latter — it sees a
     * Theme submenu it considers empty and suppresses the entire View menu.
     *
     * <p>Each radio item also has a keyboard accelerator (⌘1/⌘2/⌘3/⌘4) so
     * the user can still switch themes even if the menu ever fails to
     * render in the system menu strip.
     */
    private void wireThemeMenu() {
        if (themeLight == null) {
            return;
        }
        javafx.scene.control.ToggleGroup group = new javafx.scene.control.ToggleGroup();
        themeLight.setToggleGroup(group);
        themeDark.setToggleGroup(group);
        themeNavy.setToggleGroup(group);
        themeForest.setToggleGroup(group);

        group.selectedToggleProperty().addListener((obs, oldT, newT) -> {
            if (newT == null) {
                return;
            }
            if (newT.getUserData() instanceof String themeName) {
                App.setActiveTheme(themeName);
                applyThemeToAllWindows();
            }
        });

        // Mirror the persisted active theme back into the menu so freshly
        // opened project windows show the correct radio selection.
        javafx.scene.control.RadioMenuItem target = switch (App.getActiveTheme()) {
            case "dark"   -> themeDark;
            case "navy"   -> themeNavy;
            case "forest" -> themeForest;
            default       -> themeLight;
        };
        target.setSelected(true);
    }

    /**
     * Pushes {@link App#getActiveTheme()} onto the scene root. Defers via
     * {@code Platform.runLater} when the scene isn't attached yet (the
     * theme menu fires during {@code initialize()}, before the FXML loader
     * finishes wiring the scene graph).
     */
    private void applyThemeToCurrentScene() {
        if (clipTable == null) {
            return;
        }
        if (clipTable.getScene() == null) {
            Platform.runLater(this::applyThemeToCurrentScene);
            return;
        }
        App.applyActiveTheme(clipTable.getScene());
    }

    /**
     * Restyles every open window (File → New Project can spawn several) so
     * a theme change never leaves stale windows behind.
     */
    private void applyThemeToAllWindows() {
        for (javafx.stage.Window w : javafx.stage.Window.getWindows()) {
            if (w.getScene() != null) {
                App.applyActiveTheme(w.getScene());
            }
        }
        // The hosting scene may not be attached yet if the theme menu fired
        // during initialize() — the deferred path covers it.
        applyThemeToCurrentScene();
    }

    /**
     * Opens a fresh main window. Each menu invocation gets its own independent
     * project state — the existing window stays open.
     */
    @FXML
    private void onMenuNewProject() {
        try {
            FXMLLoader loader = new FXMLLoader(getClass().getResource(MAIN_FXML));
            Parent root = loader.load();
            Stage stage = new Stage();
            stage.setTitle("Bintro");
            javafx.scene.Scene scene = new javafx.scene.Scene(root, 1100, 720);
            App.attachThemeStylesheet(scene);
            App.applyActiveTheme(scene);
            stage.setScene(scene);
            stage.show();
        } catch (IOException e) {
            System.err.println("MainController: failed to open new project window: " + e);
            e.printStackTrace();
        }
    }

    /** File → Open Project: read a {@code .bintro} and restore it into this window. */
    @FXML
    private void onMenuOpenProject() {
        if (analysisTask != null && analysisTask.isRunning()) {
            return;
        }
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Open Bintro Project");
        chooser.getExtensionFilters().add(
            new FileChooser.ExtensionFilter("Bintro Project", "*.bintro")
        );
        File chosen = chooser.showOpenDialog(
            selectFootageButton.getScene().getWindow());
        if (chosen == null) {
            return;
        }
        try {
            openProject(ProjectFile.read(chosen));
        } catch (Exception e) {
            statusLabel.setText("Failed to open project: " + e.getMessage());
            System.err.println("MainController: failed to read project '"
                + chosen + "': " + e);
        }
    }

    /** File → Save Project: write the current footage/script + table rows to a {@code .bintro}. */
    @FXML
    private void onSaveProject() {
        if (footageFolder == null || scriptFile == null) {
            statusLabel.setText("Load footage and a script before saving a project.");
            return;
        }
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Save Bintro Project");
        chooser.getExtensionFilters().add(
            new FileChooser.ExtensionFilter("Bintro Project", "*.bintro"));
        String projectName = footageFolder.getName();
        chooser.setInitialFileName(projectName + ".bintro");
        File chosen = chooser.showSaveDialog(
            selectFootageButton.getScene().getWindow());
        if (chosen == null) {
            return;
        }
        File target = chosen.getName().toLowerCase().endsWith(".bintro")
            ? chosen
            : new File(chosen.getParentFile(), chosen.getName() + ".bintro");

        List<ProjectFile.Match> matches = clipTable.getItems().stream()
            .map(vm -> new ProjectFile.Match(
                vm.getFilename(), vm.sceneNumber(), vm.getExportName()))
            .toList();
        ProjectFile project = new ProjectFile(projectName,
            footageFolder.getAbsolutePath(), scriptFile.getAbsolutePath(), matches);
        try {
            project.write(target);
            // A saved project is real recent work — surface it on the splash.
            RecentProjects.record(footageFolder, scriptFile);
            statusLabel.setText("Saved project to " + target.getName() + ".");
        } catch (Exception e) {
            statusLabel.setText("Failed to save project: " + e.getMessage());
            System.err.println("MainController: failed to save project: " + e);
        }
    }

    /**
     * File → Main Menu (⌘M): opens a fresh welcome window and closes this one.
     * Ignored while a run is in flight so an analysis isn't silently abandoned.
     */
    @FXML
    private void onBackToMainMenu() {
        if (analysisTask != null && analysisTask.isRunning()) {
            return;
        }
        try {
            FXMLLoader loader = new FXMLLoader(getClass().getResource("/fxml/WelcomeView.fxml"));
            Parent root = loader.load();
            Stage welcome = new Stage();
            welcome.setTitle("Bintro");
            javafx.scene.Scene scene = new javafx.scene.Scene(root, 760, 480);
            App.attachThemeStylesheet(scene);
            App.applyActiveTheme(scene);
            welcome.setResizable(false);
            welcome.setScene(scene);
            welcome.centerOnScreen();
            welcome.show();

            if (mainRoot != null && mainRoot.getScene() != null
                && mainRoot.getScene().getWindow() instanceof Stage current) {
                disposeOnClose();
                current.close();
            }
        } catch (IOException e) {
            System.err.println("MainController: failed to return to main menu: " + e);
            e.printStackTrace();
        }
    }

    @FXML
    private void onMenuQuit() {
        // Platform.exit() bypasses WINDOW_CLOSE_REQUEST, so release the
        // render pool / PDDocument / media player explicitly first.
        disposeOnClose();
        Platform.exit();
    }

    @FXML
    private void onMenuAbout() {
        Alert alert = new Alert(Alert.AlertType.INFORMATION);
        alert.setTitle("About Bintro");
        alert.setHeaderText("Bintro");
        alert.setContentText(VERSION_STRING);

        URL logoUrl = getClass().getResource(LOGO_RESOURCE);
        if (logoUrl != null) {
            try {
                ImageView graphic = new ImageView(new Image(logoUrl.toExternalForm()));
                graphic.setFitWidth(160);
                graphic.setPreserveRatio(true);
                alert.setGraphic(graphic);
            } catch (Exception ignored) {
                // Logo is optional — fall back to text-only.
            }
        }
        alert.showAndWait();
    }

    private void scrollScriptTo(int sceneNumber) {
        if (isPdfScript && pdfPageViewer != null) {
            pdfPageViewer.scrollToScene(sceneNumber);
            return;
        }
        // executeScript fails if the page hasn't finished loading; swallow.
        try {
            scriptWebView.getEngine().executeScript(
                "var el = document.getElementById('scene-" + sceneNumber + "');"
                    + " if (el) el.scrollIntoView({behavior:'smooth'});");
        } catch (Exception ignored) {
            // No script loaded yet — nothing to scroll.
        }
    }

    /**
     * Some PDF parsers glue the scene number to the heading text (e.g.
     * {@code "EXT. STREET - DAY 1"} for scene 1, or worse {@code "DAY1 1"}
     * when whitespace collapses). Strips trailing instances of the actual
     * scene number — and only the scene number — so legitimate trailing
     * digits ({@code "INT. ROOM 247"}) survive.
     */
    /**
     * Returns true when the transcript has enough signal to attempt dialogue
     * matching. Five words is the threshold from the feature spec — short
     * enough to keep utterances ("Help me!") on the dialogue path while
     * routing silent clips and one-word noises through the visual matcher.
     */
    private static boolean hasUsableTranscript(String transcript) {
        if (transcript == null) {
            return false;
        }
        String stripped = transcript.strip();
        if (stripped.isEmpty()) {
            return false;
        }
        return stripped.split("\\s+").length >= 5;
    }

    private static String cleanHeading(Scene s) {
        if (s == null || s.heading() == null) {
            return "";
        }
        String h = s.heading();
        String pattern = "\\s*" + java.util.regex.Pattern.quote(String.valueOf(s.sceneNumber())) + "\\s*$";
        String previous;
        do {
            previous = h;
            h = h.replaceAll(pattern, "");
        } while (!h.equals(previous));
        return h.strip();
    }
}

package com.bintro.ui;

import com.bintro.media.Clip;

import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.Node;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.media.Media;
import javafx.scene.media.MediaException;
import javafx.scene.media.MediaPlayer;
import javafx.scene.media.MediaView;
import javafx.scene.paint.Color;
import javafx.scene.shape.Polygon;
import javafx.scene.shape.Rectangle;
import javafx.util.Duration;

/**
 * In-app video preview for the clip review table. Selecting a row loads that
 * clip; the user can play, scrub, and adjust volume to verify the match before
 * exporting.
 *
 * <h2>Intuitive controls</h2>
 * <ul>
 *   <li>A play/pause button with crisp drawn icons (triangle / two bars),
 *       not font glyphs.</li>
 *   <li>Clicking the video surface toggles play/pause.</li>
 *   <li>The spacebar toggles play/pause when the panel has focus.</li>
 *   <li>The scrubber seeks on click <em>and</em> while dragging (live), with
 *       current / total time read-outs either side.</li>
 * </ul>
 *
 * <p>Built on JavaFX's {@code javafx.media} module (platform-native decoders).
 * Pro/cinema formats (MXF, R3D, ProRes) generally aren't decodable — those show
 * a friendly fallback message instead of the player.
 *
 * <p>Threading: every public method must be called on the FX application
 * thread.
 */
public class VideoPlayerPanel extends VBox {

    /** Icon fill — light, matching the control-bar text. */
    private static final Color ICON_FILL = Color.web("#e8e8e8");

    private final MediaView mediaView = new MediaView();
    private final StackPane mediaContainer = new StackPane();
    private final Slider scrubBar = new Slider(0, 1, 0);
    private final Slider volumeSlider = new Slider(0, 100, 80);
    private final Label currentTimeLabel = new Label("0:00");
    private final Label totalTimeLabel = new Label("0:00");
    private final Button playPauseButton = new Button();
    /** Drawn icons swapped onto the button via setGraphic — kept around so the
     *  swap is a cheap reference change, not a rebuild. */
    private final Node playIcon = buildPlayIcon();
    private final Node pauseIcon = buildPauseIcon();
    private final Label clipNameLabel = new Label("");
    private final Label fallbackLabel = new Label("");

    private MediaPlayer player;
    /** True while the user is actively scrubbing — suppresses playback-driven
     *  slider updates so the thumb doesn't fight the drag. */
    private boolean seeking = false;

    public VideoPlayerPanel() {
        setStyle("-fx-background-color: #1a1a1a; -fx-padding: 0;");
        setFocusTraversable(true);

        clipNameLabel.setStyle(
            "-fx-font-size: 10px; -fx-text-fill: #888888;"
                + " -fx-padding: 5 12 4 12;"
                + " -fx-font-family: 'System';");

        // Media area: a black StackPane hosting the MediaView, plus a hidden
        // fallback label for unsupported formats. Clicking it toggles playback.
        mediaContainer.getChildren().addAll(mediaView, fallbackLabel);
        mediaContainer.setStyle("-fx-background-color: #000000; -fx-cursor: hand;");
        mediaContainer.setMinHeight(120);
        VBox.setVgrow(mediaContainer, Priority.ALWAYS);
        mediaContainer.setOnMouseClicked(e -> {
            requestFocus();
            togglePlayPause();
        });

        mediaView.setPreserveRatio(true);
        mediaView.fitWidthProperty().bind(mediaContainer.widthProperty());
        mediaView.fitHeightProperty().bind(mediaContainer.heightProperty());

        fallbackLabel.setStyle(
            "-fx-text-fill: #cccccc; -fx-font-size: 12px;"
                + " -fx-text-alignment: center; -fx-wrap-text: true;");
        fallbackLabel.setVisible(false);
        fallbackLabel.setManaged(false);

        // ── Controls row ──
        playPauseButton.getStyleClass().add("video-play-button");
        playPauseButton.setStyle(
            "-fx-background-color: #2a2a2a;"
                + " -fx-padding: 6 10 6 10;"
                + " -fx-background-radius: 4; -fx-cursor: hand; -fx-min-width: 44px;");
        playPauseButton.setFocusTraversable(false);
        playPauseButton.setGraphic(playIcon);
        playPauseButton.setOnAction(e -> togglePlayPause());

        currentTimeLabel.setStyle(timeLabelStyle());
        totalTimeLabel.setStyle(timeLabelStyle());

        scrubBar.setStyle("-fx-accent: #c8a830;");
        scrubBar.setFocusTraversable(false);
        HBox.setHgrow(scrubBar, Priority.ALWAYS);
        // Click and drag both seek; pressing marks us as scrubbing so playback
        // updates don't yank the thumb.
        scrubBar.addEventFilter(MouseEvent.MOUSE_PRESSED, e -> {
            seeking = true;
            seekToSliderFraction(fractionAt(e.getX()));
        });
        scrubBar.addEventFilter(MouseEvent.MOUSE_DRAGGED, e ->
            seekToSliderFraction(fractionAt(e.getX())));
        scrubBar.addEventFilter(MouseEvent.MOUSE_RELEASED, e -> {
            seekToSliderFraction(fractionAt(e.getX()));
            seeking = false;
        });

        volumeSlider.setPrefWidth(80);
        volumeSlider.setStyle("-fx-accent: #cccccc;");
        volumeSlider.setFocusTraversable(false);
        Label volumeIcon = new Label("Vol");
        volumeIcon.setStyle("-fx-text-fill: #777777; -fx-font-size: 10px;");

        HBox controls = new HBox(10, playPauseButton, currentTimeLabel, scrubBar,
            totalTimeLabel, volumeIcon, volumeSlider);
        controls.setAlignment(Pos.CENTER_LEFT);
        controls.setStyle("-fx-background-color: #141414; -fx-padding: 6 12 6 12;");

        getChildren().addAll(clipNameLabel, mediaContainer, controls);

        // Spacebar = play/pause when the panel (or a child) has focus.
        setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.SPACE) {
                togglePlayPause();
                e.consume();
            }
        });
    }

    private static String timeLabelStyle() {
        return "-fx-font-family: 'System'; -fx-font-size: 11px;"
            + " -fx-text-fill: #aaaaaa; -fx-min-width: 40px;";
    }

    /** Maps a mouse X within the scrub bar to a 0..1 fraction. */
    private double fractionAt(double x) {
        double w = scrubBar.getWidth();
        if (w <= 0) {
            return 0;
        }
        return Math.max(0.0, Math.min(1.0, x / w));
    }

    /**
     * Loads a clip into the player. Any previously loaded clip is stopped and
     * disposed first. Unsupported formats display a friendly fallback message
     * instead of crashing.
     */
    public void load(Clip clip) {
        stop();
        if (clip == null) {
            clipNameLabel.setText("");
            return;
        }
        clipNameLabel.setText(clip.filename());

        try {
            Media media = new Media(clip.file().toURI().toString());
            MediaPlayer p = new MediaPlayer(media);
            this.player = p;
            mediaView.setMediaPlayer(p);
            hideFallback();
            wireUpPlayer(p, clip);
        } catch (RuntimeException e) {
            System.err.println("VideoPlayerPanel: failed to open '"
                + clip.filename() + "': " + e.getClass().getSimpleName()
                + ": " + e.getMessage());
            showUnsupportedFallback(clip);
        }
    }

    private void wireUpPlayer(MediaPlayer p, Clip clip) {
        p.currentTimeProperty().addListener((obs, oldT, now) -> {
            if (now == null || seeking) {
                return;
            }
            Duration total = p.getTotalDuration();
            if (total != null && total.greaterThan(Duration.ZERO) && !total.isUnknown()) {
                scrubBar.setValue(now.toSeconds() / total.toSeconds());
            }
            currentTimeLabel.setText(clock(now));
        });

        p.volumeProperty().bind(volumeSlider.valueProperty().divide(100));

        p.setOnEndOfMedia(() -> {
            p.seek(Duration.ZERO);
            p.pause();
            playPauseButton.setGraphic(playIcon);
        });

        p.setOnReady(() -> {
            currentTimeLabel.setText("0:00");
            totalTimeLabel.setText(clock(p.getTotalDuration()));
        });

        p.setOnError(() -> {
            MediaException err = p.getError();
            System.err.println("VideoPlayerPanel: media error for '"
                + clip.filename() + "': "
                + (err == null ? "unknown" : err.getMessage()));
            showUnsupportedFallback(clip);
        });
    }

    private void togglePlayPause() {
        if (player == null) {
            return;
        }
        if (player.getStatus() == MediaPlayer.Status.PLAYING) {
            player.pause();
            playPauseButton.setGraphic(playIcon);
        } else {
            player.play();
            playPauseButton.setGraphic(pauseIcon);
        }
    }

    /** A right-pointing triangle (~12×14 px), filled light. */
    private static Node buildPlayIcon() {
        Polygon triangle = new Polygon(
            0.0, 0.0,
            0.0, 14.0,
            12.0, 7.0);
        triangle.setFill(ICON_FILL);
        return triangle;
    }

    /** Two vertical rounded bars (~4×14 px), filled light. */
    private static Node buildPauseIcon() {
        HBox bars = new HBox(3, bar(), bar());
        bars.setAlignment(Pos.CENTER);
        return bars;
    }

    private static Rectangle bar() {
        Rectangle r = new Rectangle(4, 14);
        r.setArcWidth(2);
        r.setArcHeight(2);
        r.setFill(ICON_FILL);
        return r;
    }

    /** Seeks the player to {@code fraction} (0..1) of its duration. */
    private void seekToSliderFraction(double fraction) {
        scrubBar.setValue(fraction);
        if (player == null) {
            return;
        }
        Duration total = player.getTotalDuration();
        if (total != null && !total.isUnknown()) {
            Duration target = total.multiply(fraction);
            player.seek(target);
            currentTimeLabel.setText(clock(target));
        }
    }

    /** Formats a {@link Duration} as {@code M:SS} (or {@code H:MM:SS}). */
    private static String clock(Duration d) {
        if (d == null || d.isUnknown()) {
            return "0:00";
        }
        long t = (long) Math.floor(d.toSeconds());
        long h = t / 3600;
        long m = (t % 3600) / 60;
        long s = t % 60;
        return h > 0
            ? String.format("%d:%02d:%02d", h, m, s)
            : String.format("%d:%02d", m, s);
    }

    /**
     * Tears down the current player and resets the UI to its idle state.
     * Safe to call when nothing is loaded.
     */
    public void stop() {
        if (player != null) {
            try {
                player.stop();
            } catch (Exception ignored) {
                // Best-effort during teardown.
            }
            try {
                player.dispose();
            } catch (Exception ignored) {
                // Best-effort during teardown.
            }
            player = null;
        }
        mediaView.setMediaPlayer(null);
        seeking = false;
        scrubBar.setValue(0);
        currentTimeLabel.setText("0:00");
        totalTimeLabel.setText("0:00");
        playPauseButton.setGraphic(playIcon);
    }

    /** Releases all player resources. Call from the host stage's close-request. */
    public void dispose() {
        stop();
    }

    private void showUnsupportedFallback(Clip clip) {
        mediaView.setMediaPlayer(null);
        if (player != null) {
            try {
                player.dispose();
            } catch (Exception ignored) {
                // Best-effort.
            }
            player = null;
        }
        String ext = extensionOf(clip == null ? "" : clip.filename());
        fallbackLabel.setText("Preview not available for ." + ext + " files."
            + System.lineSeparator()
            + "Open in your system player to view.");
        fallbackLabel.setVisible(true);
        fallbackLabel.setManaged(true);
    }

    private void hideFallback() {
        fallbackLabel.setVisible(false);
        fallbackLabel.setManaged(false);
    }

    private static String extensionOf(String filename) {
        if (filename == null) {
            return "?";
        }
        int dot = filename.lastIndexOf('.');
        return dot >= 0 && dot < filename.length() - 1
            ? filename.substring(dot + 1).toLowerCase()
            : "?";
    }
}

package com.bintro.ui;

import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.StackPane;
import javafx.scene.media.Media;
import javafx.scene.media.MediaPlayer;
import javafx.scene.media.MediaView;

import java.io.InputStream;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * The branded Bintro loading animation: the logo mark with a hand-drawn "boil"
 * loop, played from {@code /media/loading.mp4} on a {@link MediaView}. The video
 * is white line-art baked onto a dark {@code #121214} background so it blends
 * seamlessly into the (always-dark) loading overlay.
 *
 * <p>Drop-in replacement for {@code FilmReelLoader}: same {@link #start()} /
 * {@link #stop()} contract (play + show / pause + hide).
 *
 * <p>Robustness: {@code javafx.scene.media.Media} can't read {@code jar:} URLs,
 * so when the resource doesn't resolve to a {@code file:} URL (packaged/fat-jar
 * builds) it's copied to a temp file and played from there. If media playback
 * is unavailable for any reason, a static poster image is shown instead — the
 * app never hangs or crashes on the loader.
 */
public class LoadingAnimation extends StackPane {

    private static final String VIDEO_RESOURCE = "/media/loading.mp4";
    private static final String POSTER_RESOURCE = "/media/loading-poster.png";
    private static final double SIZE = 180;

    private MediaPlayer player;

    public LoadingAnimation() {
        setPrefSize(SIZE, SIZE);
        setMinSize(SIZE, SIZE);
        setMaxSize(SIZE, SIZE);
        // Matches the baked video background so there's no seam against the
        // dark overlay even before the first frame paints.
        setStyle("-fx-background-color: #121214;");

        try {
            String uri = resolvePlayableUri(VIDEO_RESOURCE);
            Media media = new Media(uri);
            MediaPlayer p = new MediaPlayer(media);
            p.setCycleCount(MediaPlayer.INDEFINITE);
            p.setMute(true);
            p.setOnError(() -> showPosterFallback());

            MediaView view = new MediaView(p);
            view.setPreserveRatio(true);
            view.setFitWidth(SIZE);
            view.setFitHeight(SIZE);
            getChildren().add(view);
            this.player = p;
        } catch (Exception e) {
            System.err.println("LoadingAnimation: media unavailable, using poster: " + e);
            showPosterFallback();
        }
    }

    /**
     * Resolves a classpath resource to a URI JavaFX Media can open. A
     * {@code file:} URL (the {@code mvn javafx:run} case) is used directly;
     * anything else (e.g. {@code jar:} in a packaged build) is copied to a
     * temp file first.
     */
    private static String resolvePlayableUri(String resource) throws Exception {
        URL url = LoadingAnimation.class.getResource(resource);
        if (url == null) {
            throw new IllegalStateException("resource not found: " + resource);
        }
        if ("file".equals(url.getProtocol())) {
            return url.toExternalForm();
        }
        // Copy out of the JAR to a temp file Media can read.
        String suffix = resource.substring(resource.lastIndexOf('.'));
        Path temp = Files.createTempFile("bintro-loading", suffix);
        temp.toFile().deleteOnExit();
        try (InputStream in = LoadingAnimation.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("resource stream null: " + resource);
            }
            Files.copy(in, temp, StandardCopyOption.REPLACE_EXISTING);
        }
        return temp.toUri().toString();
    }

    /** Replaces any media content with the static poster image. */
    private void showPosterFallback() {
        // Drop a failed player if one exists.
        if (player != null) {
            try {
                player.dispose();
            } catch (Exception ignored) {
                // best-effort
            }
            player = null;
        }
        getChildren().clear();
        try (InputStream in = getClass().getResourceAsStream(POSTER_RESOURCE)) {
            if (in != null) {
                ImageView poster = new ImageView(new Image(in));
                poster.setPreserveRatio(true);
                poster.setFitWidth(SIZE);
                poster.setFitHeight(SIZE);
                getChildren().add(poster);
            }
        } catch (Exception e) {
            System.err.println("LoadingAnimation: poster fallback failed: " + e);
        }
    }

    /** Shows the loader and starts (or restarts) playback. Idempotent. */
    public void start() {
        setVisible(true);
        setManaged(true);
        if (player != null) {
            player.seek(player.getStartTime());
            player.play();
        }
    }

    /** Pauses playback and hides the loader. Idempotent. */
    public void stop() {
        if (player != null) {
            player.pause();
        }
        setVisible(false);
        setManaged(false);
    }
}

package com.bintro.ui;

import javafx.animation.FadeTransition;
import javafx.animation.Interpolator;
import javafx.animation.RotateTransition;
import javafx.scene.Group;
import javafx.scene.layout.Pane;
import javafx.scene.paint.Color;
import javafx.scene.shape.Arc;
import javafx.scene.shape.ArcType;
import javafx.scene.shape.Circle;
import javafx.scene.shape.Line;
import javafx.scene.shape.StrokeLineCap;
import javafx.util.Duration;

/**
 * A small cinematic loading indicator: a continuously rotating film reel
 * (ring + spokes + hub) with a soft shimmering highlight sweeping its rim.
 * Built from JavaFX shapes so it scales crisply and needs no image assets.
 *
 * <p>Colours are chosen to read on both light and dark overlay backgrounds.
 * Call {@link #start()} when the loader becomes visible and {@link #stop()}
 * when it's hidden so the animation isn't burning cycles off-screen.
 */
public class FilmReelLoader extends Pane {

    private static final double SIZE = 104;
    private static final double C = SIZE / 2.0;
    private static final double R = 40;
    private static final int SPOKES = 6;

    private static final Color INK = Color.web("#9aa0a6");
    private static final Color ACCENT = Color.web("#c8a830");

    private final Group reel = new Group();
    private final Arc shimmer = new Arc(C, C, R, R, 60, 70);

    private final RotateTransition spin = new RotateTransition(Duration.seconds(2.4), reel);
    private final FadeTransition glow = new FadeTransition(Duration.seconds(1.1), shimmer);

    public FilmReelLoader() {
        setPrefSize(SIZE, SIZE);
        setMinSize(SIZE, SIZE);
        setMaxSize(SIZE, SIZE);

        // Outer ring.
        Circle ring = new Circle(C, C, R);
        ring.setFill(Color.TRANSPARENT);
        ring.setStroke(INK);
        ring.setStrokeWidth(R * 0.12);

        // Hub.
        Circle hub = new Circle(C, C, R * 0.16);
        hub.setFill(ACCENT);

        reel.getChildren().add(ring);
        // Spokes radiating from the hub to the rim.
        for (int i = 0; i < SPOKES; i++) {
            double a = Math.toRadians(i * (360.0 / SPOKES));
            double x1 = C + Math.cos(a) * R * 0.22;
            double y1 = C + Math.sin(a) * R * 0.22;
            double x2 = C + Math.cos(a) * R * 0.82;
            double y2 = C + Math.sin(a) * R * 0.82;
            Line spoke = new Line(x1, y1, x2, y2);
            spoke.setStroke(INK);
            spoke.setStrokeWidth(R * 0.12);
            spoke.setStrokeLineCap(StrokeLineCap.ROUND);
            reel.getChildren().add(spoke);
        }
        reel.getChildren().add(hub);

        // Shimmer arc that sweeps the rim — a brighter overlay that pulses.
        shimmer.setType(ArcType.OPEN);
        shimmer.setFill(Color.TRANSPARENT);
        shimmer.setStroke(Color.web("#ffffff"));
        shimmer.setStrokeWidth(R * 0.12);
        shimmer.setStrokeLineCap(StrokeLineCap.ROUND);
        shimmer.setOpacity(0.0);

        getChildren().addAll(reel, shimmer);

        spin.setByAngle(360);
        spin.setInterpolator(Interpolator.LINEAR);
        spin.setCycleCount(RotateTransition.INDEFINITE);

        glow.setFromValue(0.0);
        glow.setToValue(0.55);
        glow.setAutoReverse(true);
        glow.setCycleCount(FadeTransition.INDEFINITE);
    }

    /** Starts the rotation + shimmer. Idempotent. */
    public void start() {
        setVisible(true);
        setManaged(true);
        spin.play();
        glow.play();
    }

    /** Stops the animation and parks the reel. Idempotent. */
    public void stop() {
        spin.pause();
        glow.pause();
        setVisible(false);
        setManaged(false);
    }
}

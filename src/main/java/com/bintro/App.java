package com.bintro;

import javafx.application.Application;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.text.Font;
import javafx.stage.Stage;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.Set;
import java.util.prefs.Preferences;

public class App extends Application {

    private static final String WELCOME_FXML = "/fxml/WelcomeView.fxml";
    private static final String THEME_CSS = "/css/theme.css";

    /** Default window size — comfortable for the workspace; the welcome
     *  splash simply centres within it. */
    private static final double DEFAULT_WIDTH = 1100;
    private static final double DEFAULT_HEIGHT = 720;

    /**
     * The one and only application window. Every screen (welcome, setup,
     * workspace) lives in this stage; navigation swaps the scene's root in
     * place rather than spawning windows, so window size and full-screen
     * state carry across transitions for a continuous feel.
     */
    private static Stage primaryStage;

    /**
     * Cleanup to run when the current view is navigated away from (or the app
     * closes) — e.g. a {@code MainController} releasing its PDF render pool and
     * media player. Set by the active view; cleared once run.
     */
    private static Runnable activeCleanup;

    private static final Set<String> KNOWN_THEMES = Set.of(
        "light", "dark", "navy", "forest");

    private static final String THEME_PREF_KEY = "theme";
    private static final Preferences PREFS = Preferences.userNodeForPackage(App.class);

    /**
     * Active theme name (process-wide). Updated by the theme menu so newly
     * spawned main windows pick up the same look as the existing one.
     * Restored from user preferences so it survives a relaunch.
     */
    private static volatile String activeTheme =
        sanitizeTheme(PREFS.get(THEME_PREF_KEY, "light"));

    private static String sanitizeTheme(String theme) {
        return theme != null && KNOWN_THEMES.contains(theme) ? theme : "light";
    }

    public static String getActiveTheme() {
        return activeTheme;
    }

    public static void setActiveTheme(String theme) {
        if (theme != null && KNOWN_THEMES.contains(theme)) {
            activeTheme = theme;
            PREFS.put(THEME_PREF_KEY, theme);
        }
    }

    /**
     * Applies the active theme's class to a scene root, removing any prior
     * theme class first so theme changes are idempotent.
     */
    public static void applyActiveTheme(Scene scene) {
        if (scene == null || scene.getRoot() == null) {
            return;
        }
        Parent root = scene.getRoot();
        root.getStyleClass().removeAll("theme-light", "theme-dark",
            "theme-navy", "theme-forest");
        if (!"light".equals(activeTheme)) {
            // The base palette IS the Light theme — only non-default themes
            // need an explicit class.
            root.getStyleClass().add("theme-" + activeTheme);
        }
        // JavaFX *should* re-apply CSS automatically when style classes
        // change, but a forced reapplication makes the swap immediate even
        // when descendant rules are gated on the root's class set.
        root.applyCss();
        root.layout();
    }

    /**
     * Attaches the theme stylesheet to a scene if it isn't already present.
     * Safe to call multiple times.
     */
    public static void attachThemeStylesheet(Scene scene) {
        if (scene == null) {
            return;
        }
        URL css = App.class.getResource(THEME_CSS);
        if (css == null) {
            return;
        }
        String href = css.toExternalForm();
        if (!scene.getStylesheets().contains(href)) {
            scene.getStylesheets().add(href);
        }
    }

    /** The shared application window. */
    public static Stage primaryStage() {
        return primaryStage;
    }

    /**
     * Registers a cleanup to run when the current view is replaced or the app
     * closes. Pass {@code null} to clear. The active view (typically a
     * {@code MainController}) sets this so its resources are released on
     * navigation without each screen needing its own window-close hook.
     */
    public static void setActiveCleanup(Runnable cleanup) {
        activeCleanup = cleanup;
    }

    private static void runActiveCleanup() {
        Runnable c = activeCleanup;
        activeCleanup = null;
        if (c != null) {
            try {
                c.run();
            } catch (Exception e) {
                System.err.println("App: view cleanup failed: " + e);
            }
        }
    }

    /**
     * Swaps the single window's content to a freshly-loaded FXML view,
     * preserving window size and full-screen state. Runs (and clears) any
     * pending view cleanup first. Returns the new view's controller, or
     * {@code null} on failure.
     */
    public static Object navigate(String fxmlPath) {
        if (primaryStage == null) {
            return null;
        }
        runActiveCleanup();
        try {
            FXMLLoader loader = new FXMLLoader(App.class.getResource(fxmlPath));
            Parent root = loader.load();
            Scene scene = primaryStage.getScene();
            if (scene == null) {
                scene = new Scene(root, DEFAULT_WIDTH, DEFAULT_HEIGHT);
                attachThemeStylesheet(scene);
                primaryStage.setScene(scene);
            } else {
                // Same Scene, new root — the stage keeps its size and
                // full-screen state, which is the whole point.
                scene.setRoot(root);
            }
            applyActiveTheme(scene);
            return loader.getController();
        } catch (IOException e) {
            System.err.println("App: failed to navigate to " + fxmlPath + ": " + e);
            e.printStackTrace();
            return null;
        }
    }

    @Override
    public void start(Stage stage) throws Exception {
        loadFragmentCore();
        primaryStage = stage;
        stage.setTitle("Bintro");
        // Resizable so the user can full-screen from any screen; the choice
        // then persists across navigation since the stage is never replaced.
        stage.setResizable(true);
        stage.setOnCloseRequest(e -> runActiveCleanup());

        Parent root = FXMLLoader.load(App.class.getResource(WELCOME_FXML));
        Scene scene = new Scene(root, DEFAULT_WIDTH, DEFAULT_HEIGHT);
        attachThemeStylesheet(scene);
        // Welcome screen has its own brand-locked dark styling; the theme
        // class still gets applied so any class-styled child controls render
        // consistently if they appear later.
        applyActiveTheme(scene);
        stage.setScene(scene);
        stage.centerOnScreen();
        stage.show();
    }

    /**
     * Loads the FragmentCore brand font from the classpath if present. The
     * font is treated as an optional asset — the app launches normally with
     * the CSS fallback chain if the file is missing.
     */
    private static void loadFragmentCore() {
        String[] candidates = {"/fonts/FragmentCore.ttf", "/fonts/FragmentCore.otf"};
        for (String path : candidates) {
            try (InputStream in = App.class.getResourceAsStream(path)) {
                if (in != null) {
                    Font.loadFont(in, 12);
                    return;
                }
            } catch (Exception ignored) {
                // Ignore — fall through to the next candidate / CSS fallback.
            }
        }
    }

    public static void main(String[] args) {
        // Optional dock icon. Only meaningful as a real file path — inside a
        // packaged JAR getPath() doesn't point at anything AWT can read, and
        // a missing resource must not NPE the launcher.
        URL icon = App.class.getResource("/images/bintro.icns");
        if (icon != null && "file".equals(icon.getProtocol())) {
            System.setProperty("com.apple.awt.application.icon", icon.getPath());
        }
        launch(args);
    }
}

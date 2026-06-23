package com.bintro.ui;

import com.bintro.App;
import com.bintro.RecentProjects;
import com.bintro.RecentProjects.Entry;
import com.bintro.project.ProjectFile;

import javafx.animation.FadeTransition;
import javafx.animation.Interpolator;
import javafx.animation.ParallelTransition;
import javafx.animation.TranslateTransition;
import javafx.fxml.FXML;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.util.Duration;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;

/**
 * Drives the launch screen: branded logo + New / Open actions on the left, a
 * recent-projects list on the right. New Project (or opening a recent) launches
 * the full MainView in a new {@code Stage} and closes the welcome window.
 */
public class WelcomeController {

    private static final String LOGO_RESOURCE = "/images/bintro-logo.png";
    private static final String MAIN_FXML = "/fxml/MainView.fxml";

    @FXML private HBox welcomeContent;
    @FXML private ImageView logoImage;
    @FXML private Button newProjectButton;
    @FXML private Button openProjectButton;
    @FXML private VBox recentsList;

    @FXML
    private void initialize() {
        loadLogo();
        populateRecents();
        playIntro();
    }

    private void loadLogo() {
        // Stream-based loading is more reliable than URL-based inside a JAR.
        try (InputStream in = getClass().getResourceAsStream(LOGO_RESOURCE)) {
            if (in == null) {
                System.err.println("WelcomeController: logo resource not found at "
                    + LOGO_RESOURCE);
                return;
            }
            logoImage.setImage(new Image(in));
        } catch (Exception e) {
            System.err.println("WelcomeController: failed to load logo: " + e);
        }
    }

    /** Builds a clickable card per recent project. */
    private void populateRecents() {
        if (recentsList == null) {
            return;
        }
        recentsList.getChildren().clear();
        List<Entry> entries = RecentProjects.shown();
        if (entries.isEmpty()) {
            Label empty = new Label("No recent projects yet.");
            empty.getStyleClass().add("welcome-recents-empty");
            recentsList.getChildren().add(empty);
            return;
        }
        for (Entry entry : entries) {
            recentsList.getChildren().add(buildRecentCard(entry));
        }
    }

    private Region buildRecentCard(Entry entry) {
        Label name = new Label(entry.name());
        name.getStyleClass().add("welcome-recent-name");
        Label sub = new Label(entry.subtitle());
        sub.getStyleClass().add("welcome-recent-sub");

        VBox card = new VBox(2, name, sub);
        card.getStyleClass().add("welcome-recent-card");
        if (entry.seeded()) {
            card.getStyleClass().add("welcome-recent-card-seeded");
        }
        card.setOnMouseClicked(e -> openRecent(entry));
        return card;
    }

    private void openRecent(Entry entry) {
        if (entry.isOpenable()) {
            openMain(entry.footage(), entry.script());
        } else {
            // Seeded / stale entry — just start a fresh project so the click
            // still does something graceful during a demo.
            openMain(null, null);
        }
    }

    /** Gentle fade + rise on launch. */
    private void playIntro() {
        if (welcomeContent == null) {
            return;
        }
        welcomeContent.setOpacity(0);
        welcomeContent.setTranslateY(14);
        FadeTransition fade = new FadeTransition(Duration.millis(560), welcomeContent);
        fade.setFromValue(0);
        fade.setToValue(1);
        TranslateTransition rise = new TranslateTransition(Duration.millis(560), welcomeContent);
        rise.setFromY(14);
        rise.setToY(0);
        ParallelTransition intro = new ParallelTransition(fade, rise);
        intro.setInterpolator(Interpolator.EASE_OUT);
        intro.play();
    }

    @FXML
    private void onNewProject() {
        openMain(null, null);
    }

    @FXML
    private void onOpenProject() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Open Bintro Project");
        chooser.getExtensionFilters().add(
            new FileChooser.ExtensionFilter("Bintro Project", "*.bintro")
        );
        File chosen = chooser.showOpenDialog(openProjectButton.getScene().getWindow());
        if (chosen == null) {
            return;
        }
        try {
            ProjectFile project = ProjectFile.read(chosen);
            openMainWithProject(project);
        } catch (Exception e) {
            System.err.println("WelcomeController: failed to open project '"
                + chosen + "': " + e);
        }
    }

    /**
     * Opens the main window. When {@code footage} and {@code script} are
     * supplied (reopening a recent), they're loaded into the setup screen so
     * the user can hit Run straight away.
     */
    private void openMain(File footage, File script) {
        MainController controller = openMainWindow();
        if (controller != null && footage != null && script != null) {
            controller.loadProject(footage, script);
        }
    }

    /**
     * Opens the main window and restores a saved {@code .bintro} project into
     * it (footage + script loaded, scene assignments restored, landing in the
     * workspace).
     */
    private void openMainWithProject(ProjectFile project) {
        MainController controller = openMainWindow();
        if (controller != null) {
            controller.openProject(project);
        }
    }

    /**
     * Loads MainView into a fresh stage, shows it, and closes the welcome
     * window. Returns the new window's controller (or null on failure).
     */
    private MainController openMainWindow() {
        try {
            FXMLLoader loader = new FXMLLoader(getClass().getResource(MAIN_FXML));
            Parent root = loader.load();
            MainController controller = loader.getController();
            Stage mainStage = new Stage();
            mainStage.setTitle("Bintro");
            Scene scene = new Scene(root, 1100, 720);
            App.attachThemeStylesheet(scene);
            App.applyActiveTheme(scene);
            mainStage.setScene(scene);
            mainStage.show();

            Stage welcomeStage = (Stage) newProjectButton.getScene().getWindow();
            welcomeStage.close();
            return controller;
        } catch (IOException e) {
            System.err.println("WelcomeController: failed to open main window: " + e);
            e.printStackTrace();
            return null;
        }
    }
}

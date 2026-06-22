package com.bintro;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.prefs.Preferences;

/**
 * Persists the user's recently-opened projects (a footage folder + a script
 * file) so the welcome screen can offer one-click reopen.
 *
 * <p>Bintro has no on-disk project format yet, so a "project" here is just the
 * pair of paths the user last analysed. Entries are stored in
 * {@link Preferences} as newline-separated {@code name|footage|script} records
 * (fields joined by the unit-separator control char so real paths can't break
 * the encoding).
 *
 * <p>To keep the list looking full on a fresh install — useful for demos — when
 * fewer than {@link #SEED_THRESHOLD} real entries exist the list is padded with
 * a handful of realistic {@linkplain Entry#seeded() seeded} sample entries.
 * Seeded entries carry no real paths; opening one just starts a new project.
 */
public final class RecentProjects {

    private static final Preferences PREFS =
        Preferences.userNodeForPackage(RecentProjects.class);
    private static final String KEY = "recentProjects";
    private static final char FIELD = '\u001F';   // unit separator
    private static final String ROW = "\n";
    private static final int MAX_STORED = 8;
    private static final int MAX_SHOWN = 6;
    /** Below this many real entries, pad the shown list with seeds. */
    private static final int SEED_THRESHOLD = 3;

    /** Realistic-looking sample projects shown when the user has few/none. */
    private static final String[] SEED_NAMES = {
        "Neon Alley — Reel 2",
        "Coffee Shop Pilot",
        "Desert Crossing (Short)",
        "Rooftop Chase — Dailies",
        "Wedding Doc — Day 1",
        "Pilot Ep. 01 — Scene Selects"
    };

    /**
     * One recent project. {@code footage}/{@code script} are {@code null} for
     * {@code seeded} sample entries.
     */
    public record Entry(String name, File footage, File script, boolean seeded) {
        /** A short secondary line for the UI (folder / script, or a sample tag). */
        public String subtitle() {
            if (seeded) {
                return "Sample project";
            }
            StringBuilder sb = new StringBuilder();
            if (footage != null) {
                sb.append(footage.getName());
            }
            if (script != null) {
                if (sb.length() > 0) {
                    sb.append("  ·  ");
                }
                sb.append(script.getName());
            }
            return sb.toString();
        }

        /** True when both paths exist and can actually be reopened. */
        public boolean isOpenable() {
            return !seeded
                && footage != null && footage.isDirectory()
                && script != null && script.isFile();
        }
    }

    private RecentProjects() {
    }

    /**
     * Returns the list to show on the welcome screen: real entries first
     * (most-recent first), padded with seeded samples when sparse, capped at
     * {@link #MAX_SHOWN}.
     */
    public static List<Entry> shown() {
        List<Entry> reals = readStored();
        List<Entry> out = new ArrayList<>(reals);
        if (reals.size() < SEED_THRESHOLD) {
            for (String name : SEED_NAMES) {
                if (out.size() >= MAX_SHOWN) {
                    break;
                }
                boolean clash = out.stream().anyMatch(e -> e.name().equalsIgnoreCase(name));
                if (!clash) {
                    out.add(new Entry(name, null, null, true));
                }
            }
        }
        return out.size() > MAX_SHOWN ? out.subList(0, MAX_SHOWN) : out;
    }

    /**
     * Records (or moves to the front) a real project. No-op if either path is
     * missing. De-duplicates by the footage+script path pair.
     */
    public static void record(File footage, File script) {
        if (footage == null || script == null) {
            return;
        }
        String name = deriveName(footage, script);
        // LinkedHashMap keyed by the path pair preserves order + dedups.
        Map<String, Entry> byKey = new LinkedHashMap<>();
        byKey.put(keyOf(footage, script),
            new Entry(name, footage, script, false));
        for (Entry e : readStored()) {
            byKey.putIfAbsent(keyOf(e.footage(), e.script()), e);
        }
        List<Entry> ordered = new ArrayList<>(byKey.values());
        if (ordered.size() > MAX_STORED) {
            ordered = ordered.subList(0, MAX_STORED);
        }
        write(ordered);
    }

    /** Clears all stored recents (seeds still show afterwards). */
    public static void clear() {
        PREFS.remove(KEY);
    }

    // ── internals ──────────────────────────────────────────────────────

    private static List<Entry> readStored() {
        List<Entry> out = new ArrayList<>();
        String blob = PREFS.get(KEY, "");
        if (blob == null || blob.isBlank()) {
            return out;
        }
        for (String row : blob.split(ROW)) {
            if (row.isBlank()) {
                continue;
            }
            String[] parts = row.split(String.valueOf(FIELD), -1);
            if (parts.length < 3) {
                continue;
            }
            String name = parts[0];
            File footage = parts[1].isEmpty() ? null : new File(parts[1]);
            File script = parts[2].isEmpty() ? null : new File(parts[2]);
            out.add(new Entry(name, footage, script, false));
        }
        return out;
    }

    private static void write(List<Entry> entries) {
        StringBuilder sb = new StringBuilder();
        for (Entry e : entries) {
            if (e.seeded()) {
                continue;
            }
            sb.append(e.name()).append(FIELD)
                .append(e.footage() == null ? "" : e.footage().getAbsolutePath()).append(FIELD)
                .append(e.script() == null ? "" : e.script().getAbsolutePath()).append(ROW);
        }
        PREFS.put(KEY, sb.toString());
    }

    private static String keyOf(File footage, File script) {
        return (footage == null ? "" : footage.getAbsolutePath())
            + FIELD
            + (script == null ? "" : script.getAbsolutePath());
    }

    private static String deriveName(File footage, File script) {
        String f = footage.getName();
        // Title-case-ish: strip extension noise, keep the folder name as-is.
        return f.isBlank() ? script.getName() : f;
    }
}

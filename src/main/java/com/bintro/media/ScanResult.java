package com.bintro.media;

import java.util.List;

/**
 * Outcome of a footage-folder scan: the clips that probed successfully,
 * plus how many video files were skipped and why ({@code "name: reason"}
 * lines, surfaced in the transcript log).
 */
public record ScanResult(List<Clip> clips, int skipped, List<String> skippedDetails) {

    public static ScanResult empty() {
        return new ScanResult(List.of(), 0, List.of());
    }
}

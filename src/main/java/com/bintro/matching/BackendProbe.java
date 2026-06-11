package com.bintro.matching;

import com.bintro.Config;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * One-shot reachability check for the local AI backend. Run once per
 * analysis pass so an offline backend costs a single short timeout up
 * front instead of a connection timeout per clip (and wasted frame
 * extraction in {@link VisualMatcher}).
 */
public final class BackendProbe {

    private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(3);

    private BackendProbe() {
    }

    /**
     * Returns true if the configured backend answers {@code GET /models}
     * with a 2xx. False when {@code ai.backend.url} is unset, malformed,
     * or unreachable.
     */
    public static boolean isReachable() {
        String backendUrl = Config.get("ai.backend.url");
        if (backendUrl == null || backendUrl.isBlank()) {
            return false;
        }
        try {
            HttpClient http = HttpClient.newBuilder()
                .connectTimeout(PROBE_TIMEOUT)
                .build();
            HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(SceneMatcher.joinUrl(backendUrl, "/models")))
                .timeout(PROBE_TIMEOUT)
                .GET()
                .build();
            HttpResponse<Void> resp = http.send(req, HttpResponse.BodyHandlers.discarding());
            return resp.statusCode() / 100 == 2;
        } catch (Exception e) {
            System.err.println("BackendProbe: backend unreachable: "
                + e.getClass().getSimpleName() + ": " + e.getMessage());
            return false;
        }
    }
}

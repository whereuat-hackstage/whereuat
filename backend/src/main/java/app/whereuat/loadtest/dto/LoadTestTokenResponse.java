package app.whereuat.loadtest.dto;

import java.time.Instant;
import java.util.Map;

/** Access token per user id. */
public record LoadTestTokenResponse(Map<String, String> accessTokens, Instant expiresAt) {
}

package app.whereuat.auth;

/**
 * Sessions ended: one on logout, all of the user's on password reset or account deletion. Their open WebSockets are
 * closed on every replica and their access tokens can no longer open one (design §11.2, #23).
 *
 * @param sessionId the refresh-token family that ended, or {@code null} for all of the user's sessions
 */
public record SessionsRevokedEvent(String userId, String sessionId) {

    public static SessionsRevokedEvent all(String userId) {
        return new SessionsRevokedEvent(userId, null);
    }

    public boolean covers(String userId, String sessionId) {
        return this.userId.equals(userId) && (this.sessionId == null || this.sessionId.equals(sessionId));
    }
}

package app.whereuat.auth;

/**
 * The user's sessions ended (logout, password reset, account deletion): their open WebSockets are closed on every
 * replica (design §11.2, #23). Access tokens stay valid until they expire, so a client could reconnect until then.
 */
public record SessionsRevokedEvent(String userId) {
}

package app.whereuat.user;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

public interface UserStore {

    Optional<User> findById(String id);

    Optional<User> findByUsername(String username);

    Optional<User> findByEmail(String email);

    /** Reserves a username for a user id; returns {@code false} if it's already taken. */
    boolean claimUsername(String username, String userId, Duration ttl);

    /** Reserves an email for a user id; returns {@code false} if it's already taken. */
    boolean claimEmail(String email, String userId, Duration ttl);

    /** Releases a username/email reservation, but only if it still belongs to {@code userId}. */
    void releaseUsername(String username, String userId);

    void releaseEmail(String email, String userId);

    /** Stores a pending user that disappears after {@code ttl} unless activated. */
    void createPending(User user, Duration ttl);

    /** Marks the user active and makes the user and its username/email index keys permanent. Idempotent. */
    void activate(User user, Instant verifiedAt);

    void updatePassword(String userId, String passwordHash);

    /** Sets the phone number, or removes it when {@code phone} is {@code null}. */
    void updatePhone(String userId, String phone);

    /** Invalidates every refresh token issued before {@code at}. */
    void revokeSessions(String userId, Instant at);

    void delete(User user);
}

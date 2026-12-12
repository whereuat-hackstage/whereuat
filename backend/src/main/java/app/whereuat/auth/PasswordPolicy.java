package app.whereuat.auth;

import app.whereuat.common.ApiException;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/** Password rules from design §11.1: at least 10 characters and not a common password. */
@Component
public class PasswordPolicy {
    private static final int MIN_LENGTH = 10;
    private static final int MAX_LENGTH = 128;

    private final Set<String> commonPasswords;

    public PasswordPolicy() {
        try (var stream = new ClassPathResource("common-passwords.txt").getInputStream()) {
            commonPasswords = new String(stream.readAllBytes(), StandardCharsets.UTF_8).lines()
                    .map(String::trim)
                    .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                    .map(line -> line.toLowerCase(Locale.ROOT))
                    .collect(Collectors.toUnmodifiableSet());
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    public void check(String password, String username, String email) {
        if (password == null || password.length() < MIN_LENGTH || password.length() > MAX_LENGTH) {
            throw ApiException.badRequest("WEAK_PASSWORD");
        }
        var lower = password.toLowerCase(Locale.ROOT);
        if (commonPasswords.contains(lower) || lower.equals(username) || lower.equals(email)) {
            throw ApiException.badRequest("WEAK_PASSWORD");
        }
    }
}

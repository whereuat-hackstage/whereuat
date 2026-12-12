package app.whereuat.auth;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum CodePurpose {
    VERIFY_EMAIL("verify"),
    RESET_PASSWORD("reset");

    /** Redis key prefix: {@code verify:{userId}} / {@code reset:{userId}}. */
    private final String keyPrefix;
}

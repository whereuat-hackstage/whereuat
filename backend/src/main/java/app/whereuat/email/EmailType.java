package app.whereuat.email;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum EmailType {
    VERIFY_EMAIL("verifyEmail"),
    RESET_PASSWORD("resetPassword");

    /** Template name under {@code templates/mail/{lang}/} and message key prefix {@code mail.{template}.*}. */
    private final String template;
}

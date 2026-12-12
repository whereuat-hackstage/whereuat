package app.whereuat.email;

import java.util.HashMap;
import java.util.Map;

/** An email waiting in the {@code email:outbox} stream. Only the code and username are stored, never a password. */
public record OutboxEmail(EmailType type, String to, String username, String code, String locale, int attempts) {

    public Map<String, String> toFields() {
        var fields = new HashMap<String, String>();
        fields.put("type", type.name());
        fields.put("to", to);
        fields.put("username", username);
        fields.put("code", code);
        fields.put("locale", locale);
        fields.put("attempts", Integer.toString(attempts));
        return fields;
    }

    public static OutboxEmail fromFields(Map<String, String> fields) {
        return new OutboxEmail(
                EmailType.valueOf(fields.get("type")),
                fields.get("to"),
                fields.get("username"),
                fields.get("code"),
                fields.getOrDefault("locale", "en"),
                Integer.parseInt(fields.getOrDefault("attempts", "0")));
    }

    public OutboxEmail nextAttempt() {
        return new OutboxEmail(type, to, username, code, locale, attempts + 1);
    }
}

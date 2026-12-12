package app.whereuat.email;

public record RenderedEmail(String to, String subject, String html, String text) {
}

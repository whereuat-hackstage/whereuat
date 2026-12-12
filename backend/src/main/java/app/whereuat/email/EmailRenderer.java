package app.whereuat.email;

import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Component;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

import java.util.Locale;
import java.util.Set;

@Component
@RequiredArgsConstructor
public class EmailRenderer {
    private static final Set<String> SUPPORTED_LANGUAGES = Set.of("en", "ro");

    private final TemplateEngine templateEngine;
    private final MessageSource messageSource;

    public RenderedEmail render(OutboxEmail email) {
        var language = SUPPORTED_LANGUAGES.contains(email.locale()) ? email.locale() : "en";
        var locale = Locale.forLanguageTag(language);
        var template = email.type().getTemplate();
        Object[] args = {email.username(), email.code()};

        var context = new Context(locale);
        context.setVariable("username", email.username());
        context.setVariable("code", email.code());

        var subject = messageSource.getMessage("mail." + template + ".subject", null, locale);
        var text = messageSource.getMessage("mail." + template + ".text", args, locale);
        var html = templateEngine.process("mail/" + language + "/" + template, context);
        return new RenderedEmail(email.to(), subject, html, text);
    }
}

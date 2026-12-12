package app.whereuat.email;

import com.azure.communication.email.EmailClient;
import com.azure.communication.email.EmailClientBuilder;
import com.azure.communication.email.models.EmailMessage;
import com.azure.identity.DefaultAzureCredentialBuilder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;

@Slf4j
@Configuration
public class EmailSenderConfig {

    /** Development and load tests: nothing is sent, the message (including the code) is written to the log. */
    @Bean
    @ConditionalOnProperty(name = "whereuat.email.mode", havingValue = "log", matchIfMissing = true)
    EmailSender logEmailSender() {
        return email -> log.info("[EMAIL_MODE=log] to={} subject=\"{}\" body=\"{}\"", email.to(), email.subject(), email.text());
    }

    /** Local testing with Mailpit (see compose.yaml). */
    @Bean
    @ConditionalOnProperty(name = "whereuat.email.mode", havingValue = "smtp")
    EmailSender smtpEmailSender(JavaMailSender mailSender, EmailProperties properties) {
        return email -> {
            var message = mailSender.createMimeMessage();
            var helper = new MimeMessageHelper(message, true, StandardCharsets.UTF_8.name());
            helper.setFrom(properties.from());
            helper.setTo(email.to());
            helper.setSubject(email.subject());
            helper.setText(email.text(), email.html());
            mailSender.send(message);
        };
    }

    /** Azure: Azure Communication Services Email, authenticated with the managed identity. */
    @Bean
    @ConditionalOnProperty(name = "whereuat.email.mode", havingValue = "acs")
    EmailSender acsEmailSender(EmailProperties properties) {
        var builder = new EmailClientBuilder();
        var acs = properties.acs();
        if (acs != null && StringUtils.hasText(acs.connectionString())) {
            builder.connectionString(acs.connectionString());
        } else {
            builder.endpoint(acs == null ? null : acs.endpoint())
                    .credential(new DefaultAzureCredentialBuilder().build());
        }
        EmailClient client = builder.buildClient();
        return email -> {
            var message = new EmailMessage()
                    .setSenderAddress(properties.from())
                    .setToRecipients(email.to())
                    .setSubject(email.subject())
                    .setBodyHtml(email.html())
                    .setBodyPlainText(email.text());
            var result = client.beginSend(message).waitForCompletion();
            log.info("ACS email to {} finished with status {}", email.to(), result.getStatus());
        };
    }
}

package app.whereuat.email;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * The sender implementation is chosen by {@code whereuat.email.mode} ({@code log}, {@code smtp} or {@code acs}),
 * see {@link EmailSenderConfig}.
 *
 * @param from            sender address
 * @param maxPerMinute    send rate of the mailer worker; the ACS Azure-managed domain allows 5/min
 * @param maxAttempts     attempts before an email is moved to the dead-letter stream
 * @param pollInterval    how long the worker waits when the outbox is empty
 * @param acs             Azure Communication Services settings, used when {@code mode=acs}
 */
@ConfigurationProperties("whereuat.email")
public record EmailProperties(
        String from,
        int maxPerMinute,
        int maxAttempts,
        Duration pollInterval,
        Acs acs
) {
    /**
     * @param endpoint         ACS endpoint, authenticated with the managed identity (DefaultAzureCredential)
     * @param connectionString optional; used instead of the endpoint when set (e.g. for local testing against ACS)
     */
    public record Acs(String endpoint, String connectionString) {
    }
}

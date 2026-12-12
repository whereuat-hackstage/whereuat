package app.whereuat.functions;

import com.azure.core.credential.TokenRequestContext;
import com.azure.identity.DefaultAzureCredentialBuilder;
import com.azure.storage.blob.BlobServiceClientBuilder;
import com.azure.storage.blob.sas.BlobContainerSasPermission;
import com.azure.storage.blob.sas.BlobServiceSasSignatureValues;
import com.microsoft.azure.functions.ExecutionContext;
import com.microsoft.azure.functions.annotation.FunctionName;
import com.microsoft.azure.functions.annotation.TimerTrigger;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.logging.Level;

/**
 * Hourly copy of the Redis database to Blob Storage (design §6.4, #8): the only backup outside the cache. The
 * Function's managed identity calls the AMR export action (Contributor on the cache) and creates a short-lived user
 * delegation SAS for the backup container (Storage Blob Data Owner). Blobs older than 24 h are deleted by a lifecycle
 * rule. Restore steps: functions/qr/README.md.
 */
public class RedisExportFunction {
    private static final URI ARM = URI.create("https://management.azure.com");
    // AMR refuses a SAS that ends less than 1 h after it checks it; 2 h covers the export's 20 min timeout.
    private static final Duration SAS_LIFETIME = Duration.ofHours(2);

    @FunctionName("RedisExport")
    public void run(@TimerTrigger(name = "timer", schedule = "0 0 * * * *") String timer, ExecutionContext context)
            throws Exception {
        try {
            var databaseId = required("REDIS_DATABASE_ID");
            var blobEndpoint = required("BACKUP_BLOB_ENDPOINT");
            var container = System.getenv().getOrDefault("BACKUP_CONTAINER", "redis-backups");
            var credential = new DefaultAzureCredentialBuilder().build();
            var blobs = new BlobServiceClientBuilder().endpoint(blobEndpoint).credential(credential).buildClient();
            var containerClient = blobs.getBlobContainerClient(container);

            var exporter = new RedisExporter(ARM, databaseId,
                    () -> credential.getTokenSync(new TokenRequestContext().addScopes("https://management.azure.com/.default"))
                            .getToken(),
                    folder -> {
                        var now = OffsetDateTime.now();
                        var key = blobs.getUserDelegationKey(now.minusMinutes(5), now.plus(SAS_LIFETIME));
                        // What AMR export requires (Microsoft Learn, "Import and Export data in Azure Managed Redis").
                        var permissions = new BlobContainerSasPermission().setReadPermission(true)
                                .setAddPermission(true).setCreatePermission(true).setWritePermission(true)
                                .setDeletePermission(true).setTagsPermission(true).setMovePermission(true);
                        var sas = containerClient.generateUserDelegationSas(
                                new BlobServiceSasSignatureValues(now.plus(SAS_LIFETIME), permissions), key);
                        return containerClient.getBlobContainerUrl() + "/" + folder + "?" + sas;
                    },
                    Clock.systemUTC(), Duration.ofSeconds(15), Duration.ofMinutes(20));
            var folder = exporter.export();
            context.getLogger().info("Redis export finished: " + container + "/" + folder);
        } catch (Exception exception) {
            // Logged as SEVERE (the alert in #25 fires on it), including missing settings, and rethrown so the run
            // counts as failed; any SAS signature an error body might echo is removed first.
            var message = "Redis export failed: " + String.valueOf(exception.getMessage()).replaceAll("sig=[^&\"\\s]+", "sig=***");
            context.getLogger().log(Level.SEVERE, message);
            throw new IllegalStateException(message);
        }
    }

    private static String required(String name) {
        var value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is not set");
        }
        return value;
    }
}

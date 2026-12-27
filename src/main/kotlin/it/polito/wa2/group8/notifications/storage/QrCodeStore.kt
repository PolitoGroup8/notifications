package it.polito.wa2.group8.notifications.storage

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.stereotype.Component
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.S3Configuration
import java.net.URI
import java.time.Duration

/** Where the QR images of the tickets are read from. An interface, so tests can replace it. */
interface QrCodeStore {
    /** The PNG image stored under [key]; throws if it cannot be read. */
    fun download(key: String): ByteArray
}

/**
 * Connection to RustFS, read from `notifications.rustfs.*`. Same variables (RUSTFS_*) and
 * same bucket as Tickets, which uploads the images there.
 *
 * @property timeout   limit of one whole download, retries of the SDK included: the sending
 *                     job keeps its database transaction open while it waits.
 * @property maxQrSize largest image accepted, in bytes: a QR image is a few KB, anything much
 *                     bigger is not a QR code and is not loaded into memory.
 */
@ConfigurationProperties("notifications.rustfs")
data class RustFsProperties(
    val endpoint: URI,
    val bucket: String,
    val accessKey: String,
    val secretKey: String,
    val region: String = "us-east-1",
    val timeout: Duration = Duration.ofSeconds(5),
    val maxQrSize: Long = 1_048_576,
) {
    init {
        require(bucket.isNotBlank()) { "notifications.rustfs.bucket must not be blank" }
        require(accessKey.isNotBlank() && secretKey.isNotBlank()) {
            "notifications.rustfs.access-key and secret-key must be set (RUSTFS_ACCESS_KEY, RUSTFS_SECRET_KEY)"
        }
    }

    /** The secret key never ends up in a log or an error message. */
    override fun toString() = "RustFsProperties(endpoint=$endpoint, bucket=$bucket, region=$region)"
}

@Configuration
@EnableConfigurationProperties(RustFsProperties::class)
class RustFsConfig {

    /**
     * S3 client: RustFS speaks the same API as Amazon S3.
     * - path-style addressing (http://host:9000/bucket/key): RustFS does not serve buckets as
     *   subdomains (http://bucket.host:9000/key), which is the SDK default;
     * - the region is required by the request signature, RustFS ignores its value;
     * - the client opens no connection when created, only on the first download.
     */
    @Bean(destroyMethod = "close")
    fun rustFsClient(properties: RustFsProperties): S3Client =
        S3Client.builder()
            .endpointOverride(properties.endpoint)
            .region(Region.of(properties.region))
            .credentialsProvider(
                StaticCredentialsProvider.create(AwsBasicCredentials.create(properties.accessKey, properties.secretKey)),
            )
            .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
            .httpClientBuilder(
                UrlConnectionHttpClient.builder()
                    .connectionTimeout(properties.timeout)
                    .socketTimeout(properties.timeout),
            )
            .overrideConfiguration { it.apiCallTimeout(properties.timeout) }
            .build()
}

/**
 * Reads the QR images from the bucket of Tickets. Read only: Notifications never writes there.
 * Any error (RustFS down, image missing, wrong credentials) is thrown to the sending job,
 * which schedules a new attempt of the email.
 */
@Component
class RustFsQrCodeStore(
    private val s3: S3Client,
    private val properties: RustFsProperties,
) : QrCodeStore {

    override fun download(key: String): ByteArray =
        s3.getObject { it.bucket(properties.bucket).key(key) }.use { image ->
            // Reads at most one byte more than the limit, so an object that is too big is
            // recognised without loading it all.
            val bytes = image.readNBytes(Math.toIntExact(properties.maxQrSize) + 1)
            check(bytes.size <= properties.maxQrSize) { "QR image $key is bigger than ${properties.maxQrSize} bytes" }
            bytes
        }
}

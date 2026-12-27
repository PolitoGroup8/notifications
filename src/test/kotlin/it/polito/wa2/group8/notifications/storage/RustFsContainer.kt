package it.polito.wa2.group8.notifications.storage

import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.S3Configuration
import software.amazon.awssdk.services.s3.model.NoSuchBucketException
import java.net.URI

/**
 * A real RustFS, started in Docker for the tests: same image as the docker compose of Tickets.
 * The test plays the role of Tickets: it creates the bucket and uploads the QR images.
 */
class RustFsContainer : GenericContainer<RustFsContainer>("rustfs/rustfs:1.0.6") {

    init {
        withCommand("/data")
        withEnv("RUSTFS_ACCESS_KEY", ACCESS_KEY)
        withEnv("RUSTFS_SECRET_KEY", SECRET_KEY)
        withExposedPorts(PORT)
        waitingFor(Wait.forHttp("/health/ready").forPort(PORT))
    }

    val endpoint: String get() = "http://$host:${getMappedPort(PORT)}"

    /** An S3 client with full access, as Tickets has: the tests use it to prepare the bucket. */
    val client: S3Client by lazy {
        S3Client.builder()
            .endpointOverride(URI.create(endpoint))
            .region(Region.US_EAST_1)
            .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(ACCESS_KEY, SECRET_KEY)))
            .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
            .httpClient(UrlConnectionHttpClient.create())
            .build()
    }

    fun createBucketIfMissing(bucket: String) {
        try {
            client.headBucket { it.bucket(bucket) }
        } catch (_: NoSuchBucketException) {
            client.createBucket { it.bucket(bucket) }
        }
    }

    fun upload(bucket: String, key: String, content: ByteArray) {
        client.putObject({ it.bucket(bucket).key(key).contentType("image/png") }, RequestBody.fromBytes(content))
    }

    companion object {
        const val ACCESS_KEY = "test-access-key"
        const val SECRET_KEY = "test-secret-key"
        private const val PORT = 9000
    }
}

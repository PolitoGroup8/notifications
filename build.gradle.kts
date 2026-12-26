plugins {
    kotlin("jvm") version "2.3.21"
    kotlin("plugin.spring") version "2.3.21"
    kotlin("plugin.jpa") version "2.3.21"
    id("org.springframework.boot") version "4.1.2"
    id("io.spring.dependency-management") version "1.1.7"
}

group = "it.polito.wa2.group8"
version = "0.0.1-SNAPSHOT"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

repositories {
    mavenCentral()
}

dependencies {
    // web: health endpoint and RFC 9457 problem documents
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    // JSON <-> Kotlin data classes (constructor parameters, nullability, default values)
    implementation("tools.jackson.module:jackson-module-kotlin")

    // tokens of Keycloak
    implementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server")

    // persistence: incoming_messages (duplicates) and email_notifications (history + retry queue)
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    runtimeOnly("org.postgresql:postgresql")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.flywaydb:flyway-database-postgresql")

    // RabbitMQ: consumer of the TicketsIssued events
    implementation("org.springframework.boot:spring-boot-starter-amqp")

    // email: sends through an SMTP server (Mailpit in development)
    implementation("org.springframework.boot:spring-boot-starter-mail")

    // QR images: downloaded from the RustFS bucket of Tickets through its S3 API.
    // Only the blocking client over the JDK HTTP connection: the default Apache and Netty
    // HTTP clients of the SDK are not needed.
    implementation(platform("software.amazon.awssdk:bom:2.61.2"))
    implementation("software.amazon.awssdk:s3") {
        exclude(group = "software.amazon.awssdk", module = "apache-client")
        exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
    }
    implementation("software.amazon.awssdk:url-connection-client")

    // PDF attached to the email: one page per ticket, with its QR code
    implementation("org.apache.pdfbox:pdfbox:3.0.8")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")

    // testcontainers: real PostgreSQL and RabbitMQ, started in Docker during the tests
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testImplementation("org.testcontainers:testcontainers-rabbitmq")
    // waits until an asynchronous effect (e.g. a consumed message) becomes visible
    testImplementation("org.awaitility:awaitility-kotlin")
}

kotlin {
    compilerOptions {
        freeCompilerArgs.addAll("-Xjsr305=strict", "-Xannotation-default-target=param-property")
    }
}

tasks.withType<Test> {
    useJUnitPlatform()
}

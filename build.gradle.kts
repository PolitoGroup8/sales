plugins {
    kotlin("jvm") version "2.3.21"
    kotlin("plugin.spring") version "2.3.21"
    id("org.springframework.boot") version "4.1.2"
    id("io.spring.dependency-management") version "1.1.7"
    kotlin("plugin.jpa") version "2.3.21"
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

// ─── Source sets ──────────────────────────────────────────────────────────────
sourceSets {
    create("integrationTest") {
        kotlin.srcDir("src/integrationTest/kotlin")
        compileClasspath += sourceSets["main"].output + sourceSets["test"].output
        runtimeClasspath += sourceSets["main"].output + sourceSets["test"].output
    }
}

val integrationTestImplementation =
    configurations.getByName("integrationTestImplementation") {
        extendsFrom(configurations["testImplementation"])
    }
val integrationTestRuntimeOnly =
    configurations.getByName("integrationTestRuntimeOnly") {
        extendsFrom(configurations["testRuntimeOnly"])
    }

// Static Mockito agent: avoids JVM self-attach on JDK 21+.
val mockitoAgent = configurations.create("mockitoAgent")

// ─── Dependencies ─────────────────────────────────────────────────────────────
dependencies {
    implementation("org.springframework.boot:spring-boot-starter")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")

    // tokens of Keycloak
    implementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server")
    implementation("org.springframework.boot:spring-boot-starter-security-oauth2-client")

    // jackson
    implementation("tools.jackson.module:jackson-module-kotlin")

    // rabbitMQ
    implementation("org.springframework.boot:spring-boot-starter-amqp")

    // postgres
    runtimeOnly("org.postgresql:postgresql")

    // flyway
    implementation("org.flywaydb:flyway-core")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.flywaydb:flyway-database-postgresql")

    // ── Unit test ────────────────────────────────────────────────────────────
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.mockito.kotlin:mockito-kotlin:6.4.0")
    mockitoAgent("org.mockito:mockito-core") { isTransitive = false }
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testImplementation(kotlin("test"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")

    // ── Integration test (Testcontainers) ────────────────────────────────────
    integrationTestImplementation("org.testcontainers:testcontainers:1.21.4")
    integrationTestImplementation("org.testcontainers:junit-jupiter:1.21.4")
    integrationTestImplementation("org.testcontainers:postgresql:1.21.4")
    integrationTestImplementation("org.testcontainers:rabbitmq:1.21.4")
    integrationTestImplementation("org.springframework.amqp:spring-rabbit-test")
}

kotlin {
    compilerOptions {
        freeCompilerArgs.addAll("-Xjsr305=strict", "-Xannotation-default-target=param-property")
    }
}

// ─── Tasks ────────────────────────────────────────────────────────────────────
tasks.withType<Test> {
    useJUnitPlatform()

    testLogging {
        events("failed", "skipped")
        showStandardStreams = false
    }

    doFirst {
        jvmArgs(
            "-Xshare:off",
            "-javaagent:${mockitoAgent.asPath}"
        )
    }
}

// Unit tests: ./gradlew test
tasks.named<Test>("test") {
    description = "Runs unit tests (no Docker required)."
    group = "verification"
}

// Integration tests: ./gradlew integrationTest (requires Docker)
tasks.register<Test>("integrationTest") {
    description = "Runs integration tests with Testcontainers (requires Docker)."
    group = "verification"
    testClassesDirs = sourceSets["integrationTest"].output.classesDirs
    classpath = sourceSets["integrationTest"].runtimeClasspath
    shouldRunAfter("test")
    useJUnitPlatform()
}

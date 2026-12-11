// FROZEN after wave 0 (package 0A). Changes go through a CCR, see docs/CONTRACTS.md.
import com.diffplug.spotless.LineEnding
import org.gradle.api.tasks.testing.logging.TestExceptionFormat

plugins {
    java
    id("org.springframework.boot") version "4.2.0"
    id("io.spring.dependency-management") version "1.1.7"
    id("com.diffplug.spotless") version "8.12.0"
}

group = "cz.propertytracker"
version = "0.1.0-SNAPSHOT"
description = "Property tracker"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

repositories {
    mavenCentral()
}

val jsoupVersion = "1.24.1"
val crawlerCommonsVersion = "1.6"
val wiremockVersion = "3.13.2"
val archunitVersion = "1.5.1"
val googleJavaFormatVersion = "2.0.0"
// P2-D: official MCP Java SDK (stateless streamable-HTTP servlet transport, Jackson 3 mapper)
val mcpSdkVersion = "2.2.1"

// Live smoke tests against the real sites. Never part of `build`; run explicitly with
// ./gradlew liveTest -Plive.source=idnes [-Plive.maxPages=1] [-Plive.details=2]
val liveTest: SourceSet = sourceSets.create("liveTest") {
    compileClasspath += sourceSets.main.get().output + sourceSets.test.get().output
    runtimeClasspath += sourceSets.main.get().output + sourceSets.test.get().output
}
configurations[liveTest.implementationConfigurationName].extendsFrom(configurations.testImplementation.get())
configurations[liveTest.runtimeOnlyConfigurationName].extendsFrom(configurations.testRuntimeOnly.get())

val mockitoAgent: Configuration = configurations.create("mockitoAgent")

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-restclient")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-thymeleaf")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.flywaydb:flyway-database-postgresql")
    implementation("org.apache.httpcomponents.client5:httpclient5")
    implementation("org.jsoup:jsoup:$jsoupVersion")
    implementation("com.github.crawler-commons:crawler-commons:$crawlerCommonsVersion")
    implementation("io.modelcontextprotocol.sdk:mcp:$mcpSdkVersion")
    runtimeOnly("org.postgresql:postgresql")
    annotationProcessor("org.springframework.boot:spring-boot-configuration-processor")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-starter-actuator-test")
    testImplementation("org.springframework.boot:spring-boot-starter-flyway-test")
    testImplementation("org.springframework.boot:spring-boot-starter-jdbc-test")
    testImplementation("org.springframework.boot:spring-boot-starter-restclient-test")
    testImplementation("org.springframework.boot:spring-boot-starter-security-test")
    testImplementation("org.springframework.boot:spring-boot-starter-thymeleaf-test")
    testImplementation("org.springframework.boot:spring-boot-starter-validation-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testImplementation("org.wiremock:wiremock-standalone:$wiremockVersion")
    testImplementation("com.tngtech.archunit:archunit-junit5:$archunitVersion")
    testImplementation("org.awaitility:awaitility")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")

    mockitoAgent("org.mockito:mockito-core") { isTransitive = false }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-parameters", "-Xlint:deprecation,unchecked"))
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    // Attach Mockito as an agent instead of letting it self-attach (blocked by default in future JDKs).
    jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-javaagent:${mockitoAgent.singleFile}", "-Xshare:off") })
    systemProperty("user.timezone", "UTC")
    testLogging {
        events("failed", "skipped")
        exceptionFormat = TestExceptionFormat.FULL
    }
}

val liveTestTask = tasks.register<Test>("liveTest") {
    description = "Runs live smoke tests against the real sites (makes real requests; never part of build)."
    group = "verification"
    testClassesDirs = liveTest.output.classesDirs
    classpath = liveTest.runtimeClasspath
    shouldRunAfter(tasks.test)
    outputs.upToDateWhen { false }
    listOf("live.source", "live.maxPages", "live.details").forEach { key ->
        providers.gradleProperty(key).orNull?.let { systemProperty(key, it) }
    }
}

// Compile (but never run) the live tests as part of `check`, so they cannot rot.
tasks.named("check") {
    dependsOn(tasks.named(liveTest.classesTaskName))
}

tasks.jar {
    enabled = false
}

tasks.bootJar {
    archiveFileName = "property-tracker.jar"
}

spotless {
    lineEndings = LineEnding.UNIX
    java {
        target("src/*/java/**/*.java")
        googleJavaFormat(googleJavaFormatVersion)
        trimTrailingWhitespace()
        endWithNewline()
    }
}

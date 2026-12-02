import org.jetbrains.intellij.platform.gradle.IntelliJPlatform
import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.tasks.VerifyPluginTask
import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import java.time.Duration

plugins {
    id("java")
    id("org.jetbrains.intellij.platform") version "2.19.0"
}

group = "com.couchbase"
version = "1.1.13"
java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

sourceSets["main"].java.srcDirs("src/main/gen")

val uiTestSourceSet = sourceSets.create("uiTest") {
    compileClasspath += sourceSets["test"].compileClasspath
    runtimeClasspath += sourceSets["test"].runtimeClasspath
}

repositories {
    mavenLocal()
    mavenCentral()
    gradlePluginPortal()
    maven {
        url = uri("https://mobile.maven.couchbase.com/maven2/dev/")
        content { includeGroupByRegex("com\\.couchbase.*") }
    }
    intellijPlatform {
        defaultRepositories()
    }
}

configurations.configureEach {
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib")
    exclude(group = "org.jsoup", module = "jsoup")          // let IDE's jsoup win
}

dependencies {
    implementation("org.projectlombok:lombok:1.18.48")
    implementation(files("lib/couchbase-lite-java-ee-3.1.3-7-release.jar"))
    annotationProcessor("org.projectlombok:lombok:1.18.48")
    compileOnly("org.projectlombok:lombok:1.18.48")
    implementation("com.couchbase.client:java-client:3.13.0")
    implementation("org.slf4j:slf4j-simple:2.0.20")
    implementation("org.eclipse.jgit:org.eclipse.jgit:7.8.0.202609011348-r")
    implementation("com.google.code.gson:gson:2.14.0")
    // IntelliJ 2026.3 no longer exposes Jackson to plugin class loaders, so bundle it (the whole window failed to build without it).
    implementation("com.fasterxml.jackson.core:jackson-databind:2.18.12")

    implementation("software.amazon.awssdk:dynamodb:2.56.0")
    implementation("software.amazon.awssdk:auth:2.56.0")
    implementation("org.mongodb:mongodb-driver-sync:5.13.0")

    implementation("com.opencsv:opencsv:5.12.0") // OpenCSV
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    testImplementation("org.mockito:mockito-core:5.24.0")
    testImplementation("org.junit.jupiter:junit-jupiter-api:5.14.4")
    testImplementation("org.junit.jupiter:junit-jupiter-engine:5.14.4")

    testImplementation("org.testcontainers:couchbase:1.21.4") {
        // The IDE bundles commons-compress 1.27 (lib-client.jar) and its Decompressor links against it; the older
        // copy Testcontainers pulls in would shadow it on the test classpath and break tar extraction in tests.
        exclude(group = "org.apache.commons", module = "commons-compress")
    }
    testImplementation("junit:junit:4.13.2")

    add(uiTestSourceSet.implementationConfigurationName, "org.assertj:assertj-swing:3.17.1")

    intellijPlatform {
        intellijIdeaCommunity("2025.2")
        bundledPlugin("com.intellij.java")
        bundledPlugin("com.intellij.modules.json")
        testFramework(TestFrameworkType.Platform)
    }
}

// Real Swing dialogs driven by a robot. Keep display/Docker requirements out of `test`.
val uiTest = intellijPlatformTesting.testIde.register("uiTest") {
    sandboxDirectory = layout.buildDirectory.dir("ui-test-sandbox")
    task {
        description = "Runs plugin dialog UI tests (requires a display and Docker)."
        group = "verification"
        testClassesDirs = uiTestSourceSet.output.classesDirs
        // Use the IDE's JNA classes with its native library. Testcontainers brings an
        // older JNA whose ABI does not match the native library selected by the IDE.
        classpath = (classpath + uiTestSourceSet.runtimeClasspath).filter {
            !it.name.startsWith("jna-")
        }
        systemProperty("java.awt.headless", "false")
        // Exercise production background behavior; unit-test mode otherwise pumps only
        // non-input events while waiting synchronously for background tasks.
        systemProperty("intellij.progress.task.ignoreHeadless", "true")
        systemProperty("cb.certificate.demo", providers.gradleProperty("certificateDemoTests").getOrElse("false"))
        systemProperty("ui.test.artifacts", layout.buildDirectory.dir("reports/uiTest/artifacts").get().asFile)
        maxParallelForks = 1
        exclude("**/CriticalGuiSmokeTest.class")
        // Stop a hung run well before the 30-minute CI job limit, so the step fails instead of being cancelled.
        timeout = Duration.ofMinutes(20)
        if (providers.gradleProperty("uiTestsWithoutDocker").map(String::toBoolean).getOrElse(false)) {
            exclude("**/*CouchbaseUiTest.class")
        }
        testLogging {
            // "started" shows which test a hung run is stuck in.
            events("started", "passed", "skipped", "failed")
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }
    }
}

// Allocate actual native window peers on each supported Linux toolkit. No Robot or
// desktop portal is used; tools/run-critical-gui-tests.py supplies isolated displays.
val criticalGuiSmokeTest = intellijPlatformTesting.testIde.register("criticalGuiSmokeTest") {
    sandboxDirectory = layout.buildDirectory.dir("critical-gui-sandbox")
    task {
        description = "Opens critical plugin windows using real X11 or Wayland peers."
        group = "verification"
        testClassesDirs = uiTestSourceSet.output.classesDirs
        classpath = (classpath + uiTestSourceSet.runtimeClasspath).filter { !it.name.startsWith("jna-") }
        include("**/CriticalGuiSmokeTest.class")
        systemProperty("java.awt.headless", "false")
        systemProperty("awt.toolkit.name", providers.gradleProperty("guiToolkit").getOrElse("XToolkit"))
        maxParallelForks = 1
        testLogging {
            events("passed", "skipped", "failed")
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }
    }
}

// Launches the plugin in IntelliJ IDEA 2026.3 (the build customers are on): ./gradlew runIde263
intellijPlatformTesting.runIde.register("runIde263") {
    type = IntelliJPlatformType.IntellijIdea
    version = "2026.3"
}

// End-to-end smoke test target: opens a fixture project in IntelliJ IDEA 2026.3 with the Couchbase window showing.
// Run it through tools/e2e-ide-smoke.py, which also checks the IDE log for plugin errors.
intellijPlatformTesting.runIde.register("e2eIde263") {
    type = IntelliJPlatformType.IntellijIdea
    version = "2026.3"
    task {
        args(layout.projectDirectory.dir("tools/e2e/fixture-project").asFile.absolutePath)
        jvmArgs("-Dcouchbase.e2e=true", "-Didea.trust.all.projects=true", "-Dide.show.tips.on.startup.default.value=false",
                "-Didea.initially.ask.config=never", "-Dnosplash=true", "-Djb.consents.confirmation.enabled=false")
    }
}

// Configure Gradle IntelliJ Plugin
// Read more: https://plugins.jetbrains.com/docs/intellij/tools-gradle-intellij-plugin.html
intellijPlatform {
    pluginConfiguration {
        id = "com.couchbase.couchbase-intellij-plugin"
        name = "Couchbase"
        version = "${project.version}"
        description = """
            Couchbase is an award-winning distributed NoSQL cloud database that delivers unmatched versatility, performance, scalability, and financial value for all of your cloud, mobile, on-premises, hybrid, distributed cloud, and edge computing applications.<br>
                        The plugin provides integrated support for Couchbase within the IntelliJ IDEA, making it easier to interact with your Couchbase databases directly from your development environment.<br>
                        <ul>
                          <li><strong>Connection Management:</strong> Easily connect to your local or remote Couchbase clusters and manage your connections within the IntelliJ IDEA.</li>
                          <li><strong>Data Manipulation:</strong> View, add, update, and delete documents in your Couchbase buckets directly from IntelliJ.</li>
                          <li><strong>SQL++ Support:</strong> Write and execute SQL++ queries from within IntelliJ. The plugin includes syntax highlighting, error checking, and auto-completion features for SQL++ (previously known as N1QL), making it easier to write and debug your queries.</li>
                        </ul>
                        For more information visit the
                        <a href="https://github.com/couchbaselabs/couchbase_jetbrains_plugin">project repo</a>.
        """.trimIndent()
        changeNotes = """
            1.1.13  - fixes the missing Couchbase tool window on IntelliJ 2026.3 (Jackson is now bundled with the plugin); cbimport, cbexport and cbsh install correctly on Linux
            1.1.12  - paged collection browsing with search and favorites, certificate authentication, copy/paste of documents in the explorer, sortable and searchable query results, explain panel theming, tree keyboard support, bucket overview and drop index, and a more responsive UI on large scopes
            1.1.11  - removes the Capella iQ chat tab and its Capella login; dependency upgrades (Couchbase Java SDK 3.13), removal of deprecated APIs, compatibility with IntelliJ 2025.2 (252) up to 2027.3 (273.*); dropped support for 2025.1
            1.1.10  - compatibility with intellij 262.*
            1.1.9   - compatibility with intellij 261.*
            1.1.8   - fixes issue connecting to Capella clusters via private link endpoint
            1.1.7   - fixes for SQL++ BETWEEN clause and comments grammar 
            1.1.6.3 - adds support for 2025.2
            1.1.6.2 — adds support for 2025.1
        """.trimIndent()
        ideaVersion {
            sinceBuild = "252"
            untilBuild = "273.*"
        }
        vendor {
            name = "Couchbase"
            url = "https://www.couchbase.com"
            email = "devadvocates@couchbase.com"
        }
    }
    pluginVerification {
        failureLevel = listOf(
            VerifyPluginTask.FailureLevel.COMPATIBILITY_PROBLEMS,
            VerifyPluginTask.FailureLevel.INVALID_PLUGIN,
            VerifyPluginTask.FailureLevel.NOT_DYNAMIC,
            VerifyPluginTask.FailureLevel.DEPRECATED_API_USAGES,
            VerifyPluginTask.FailureLevel.SCHEDULED_FOR_REMOVAL_API_USAGES,
            VerifyPluginTask.FailureLevel.INTERNAL_API_USAGES,
            VerifyPluginTask.FailureLevel.OVERRIDE_ONLY_API_USAGES,
            VerifyPluginTask.FailureLevel.NON_EXTENDABLE_API_USAGES,
            VerifyPluginTask.FailureLevel.MISSING_DEPENDENCIES,
        )
        ides {
            create(IntelliJPlatformType.IntellijIdeaCommunity, "2025.2")
            create(IntelliJPlatformType.IntellijIdea, "2026.2")
            create(IntelliJPlatformType.IntellijIdea, "2026.3")
            create(IntelliJPlatformType.IntellijIdeaCommunity, "LATEST-EAP-SNAPSHOT") {
                useInstaller = false
            }
        }
    }
}

tasks.wrapper {
    gradleVersion = "9.8.1"
}
//intellij {
//    version.set("2025.1")
//    type.set("IC") // Target IDE Platform
//
//    plugins.set(listOf("com.intellij.java", "org.jetbrains.plugins.terminal"))
//    plugins.add("json")
//    plugins.add("intellij.json.backend")
//}

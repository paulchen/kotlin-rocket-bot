import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import org.openapitools.generator.gradle.plugin.tasks.GenerateTask
import org.openapitools.generator.gradle.plugin.tasks.ValidateTask
import java.net.URI
import java.nio.file.Files
import java.security.MessageDigest

val reflectionsVersion = "0.10.2"
val coroutinesVersion = "1.11.0"
val ktorVersion = "3.6.2"
val jacksonVersion = "2.23.0"
val ktormVersion = "4.2.1"
val kotlinVersion = "2.4.21"
val okhttpVersion = "5.5.1"

plugins {
    id("kotlin-rocket-bot.conventions")
    kotlin("jvm") version "2.4.21"
    application
    groovy
    id("org.openapi.generator") version "7.28.0"
    id("com.github.ben-manes.versions") version "0.54.0"
    id("jacoco")
    id("org.sonarqube") version "7.6.0.18749"
}

tasks.named<com.github.benmanes.gradle.versions.updates.DependencyUpdatesTask>("dependencyUpdates").configure {
    gradleReleaseChannel = "current"
}

tasks.withType<com.github.benmanes.gradle.versions.updates.DependencyUpdatesTask> {
    rejectVersionIf {
        candidate.version.lowercase().contains("alpha") ||
                candidate.version.lowercase().contains("beta") ||
                candidate.version.lowercase().contains("rc") ||
                candidate.version.lowercase().contains("-m")
    }
}

sourceSets {
    main {
        java {
            srcDirs(
                "src/main/kotlin",
                "build/generated/openapi/src/main/kotlin",
                "build/generated/reactions/src/main/kotlin",
                "build/generated/archive/src/main/kotlin"
            )
        }
        resources {
            srcDirs("build/generated/resources")
        }
    }
}

dependencies {
    implementation(project(":unicode"))

    implementation(platform("org.jetbrains.kotlin:kotlin-bom:$kotlinVersion"))
    implementation("org.jetbrains.kotlin:kotlin-stdlib-jdk8:$kotlinVersion")

    implementation("at.rueckgr.kotlin.rocketbot:kotlin-rocket-lib:0.1.11-SNAPSHOT")

    implementation("io.ktor:ktor-client-jackson:$ktorVersion")
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310:$jacksonVersion")
    implementation("com.fasterxml.jackson.dataformat:jackson-dataformat-yaml:$jacksonVersion")

    implementation("org.apache.commons:commons-text:1.15.0")
    implementation("org.reflections:reflections:$reflectionsVersion")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:${coroutinesVersion}")
    implementation("at.favre.lib:bcrypt:0.10.2")

    implementation("org.postgresql:postgresql:42.7.15")
    implementation("com.kohlschutter.junixsocket:junixsocket-core:2.11.1")
    implementation("org.ktorm:ktorm-core:$ktormVersion")
    implementation("org.ktorm:ktorm-support-postgresql:$ktormVersion")

    implementation("de.focus-shift:jollyday-jaxb:2.24.0")

    // dependencies for generated OpenAPI client
    implementation("com.squareup.moshi:moshi-kotlin:1.15.2")
    implementation("com.squareup.moshi:moshi-adapters:1.15.2")
    implementation("com.squareup.okhttp3:okhttp:$okhttpVersion")
    implementation("com.squareup.okhttp3:logging-interceptor:$okhttpVersion")

    testImplementation("org.jetbrains.kotlin:kotlin-test:$kotlinVersion")
    testImplementation("org.apache.groovy:groovy-all:6.0.0")
    testImplementation("org.spockframework:spock-core:2.5-groovy-6.0")
    testImplementation("org.junit.jupiter:junit-jupiter:6.1.3")
    testImplementation("io.ktor:ktor-client-mock:$ktorVersion")
    testImplementation("org.apache.logging.log4j:log4j-core:2.26.1")
    testImplementation("com.squareup.okhttp3:mockwebserver:$okhttpVersion")
    testImplementation("commons-io:commons-io:2.22.0")
    testImplementation("org.ktorm:ktorm-support-mysql:$ktormVersion")
    testImplementation("com.h2database:h2:2.5.252")
    testImplementation("org.assertj:assertj-core:3.27.7")
}

tasks.test {
    useJUnitPlatform()
    finalizedBy("jacocoTestReport")
}

tasks.withType<KotlinCompile> {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_25
    }
    dependsOn("openApiGenerate", "generateReactionClient", "generateArchiveClient")
}

tasks.withType<GroovyCompile> {
    targetCompatibility = "25"
}

tasks.named<GroovyCompile>("compileTestGroovy") {
    classpath += files(tasks.compileTestKotlin)
}

application {
    mainClass.set("at.rueckgr.kotlin.rocketbot.MainKt")
    applicationDefaultJvmArgs = listOf(
        "--add-opens", "java.base/jdk.internal.misc=ALL-UNNAMED",
        "--add-opens", "java.base/java.nio=ALL-UNNAMED",
        "-Dio.netty.tryReflectionSetAccessible=true",
        "-agentlib:jdwp=transport=dt_socket,server=y,address=*:5005,suspend=n",
	"-Dcom.sun.management.jmxremote=true",
	"-Dcom.sun.management.jmxremote.ssl=false",
	"-Dcom.sun.management.jmxremote.authenticate=false",
	"-Dcom.sun.management.jmxremote.port=9010",
	"-Djava.rmi.server.hostname=localhost",
	"-Dcom.sun.management.jmxremote.rmi.port=9011"
    )
}

distributions {
    main {
        version = "latest"
    }
}

tasks.register("createVersionFile") {
    doLast {
        val file = file("build/generated/resources/git-revision")
        Files.createDirectories(file.parentFile.toPath())
        Files.deleteIfExists(file.toPath())

        file.appendText(String.format("revision = %s\n", runGit("git", "rev-parse", "--short", "HEAD")))
        file.appendText(String.format("commitMessage = %s\n", runGit("git", "log", "-1", "--pretty=%B")))
    }
}

fun runGit(vararg args: String) =
    project
        .providers.exec {
            commandLine(*args)
        }
        .standardOutput.asText.get()
        .split("\n")[0].trim()

tasks.processResources {
    dependsOn("createVersionFile")
}

openApiValidate {
    inputSpec.set("$projectDir/src/main/resources/openapi/api-football.yaml")
}

openApiGenerate {
    generatorName.set("kotlin")
    inputSpec.set("$projectDir/src/main/resources/openapi/api-football.yaml")
    validateSpec.set(true)
    logToStderr.set(true)
    outputDir.set("${layout.buildDirectory.get()}/generated/openapi")
    packageName.set("com.api_football")
    configOptions.put("dateLibrary", "java8")
    globalProperties.put("modelDocs", "false")
    typeMappings.put("datetime", "DateTime")
}

val reactionSpec = layout.projectDirectory.file("src/main/resources/openapi/reactions.yaml")

tasks.register<ValidateTask>("validateReactionApi") {
    inputSpec.set(reactionSpec.asFile.path)
}

tasks.register<GenerateTask>("generateReactionClient") {
    generatorName.set("kotlin")
    inputSpec.set(reactionSpec.asFile.path)
    validateSpec.set(true)
    outputDir.set(layout.buildDirectory.dir("generated/reactions"))
    packageName.set("at.rueckgr.reactions")
}

val archiveCommit = "1dc7ad952d952bf9ea998c4d3b483fd422d10200"
val archiveSha256 = "cd7492b9d831dc2809422485ae1c66e7acdbd00e679e21763cceda9b89872126"
val archiveSpec = layout.buildDirectory.file("openapi/bot-api.yaml")
val downloadArchiveSpec = tasks.register("downloadArchiveSpec") {
    val url = "https://raw.githubusercontent.com/paulchen/rocketchat-archive/$archiveCommit/backend/src/main/openapi/bot-api.yaml"
    inputs.property("url", url)
    inputs.property("sha256", archiveSha256)
    outputs.file(archiveSpec)
    doLast {
        val connection = URI(url).toURL().openConnection().apply {
            connectTimeout = 30_000
            readTimeout = 60_000
        }
        val bytes = connection.getInputStream().use { it.readBytes() }
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        check(digest == archiveSha256) { "SHA-256 mismatch for bot-api.yaml: expected $archiveSha256, got $digest" }
        val target = archiveSpec.get().asFile
        Files.createDirectories(target.parentFile.toPath())
        target.writeBytes(bytes)
    }
}

tasks.register<ValidateTask>("validateArchiveApi") {
    dependsOn(downloadArchiveSpec)
    inputSpec.set(archiveSpec)
}

tasks.register<GenerateTask>("generateArchiveClient") {
    dependsOn(downloadArchiveSpec)
    generatorName.set("kotlin")
    library.set("jvm-okhttp4")
    inputSpec.set(archiveSpec)
    validateSpec.set(true)
    outputDir.set(layout.buildDirectory.dir("generated/archive"))
    packageName.set("at.rueckgr.rocketchat.archive")
    cleanupOutput.set(true)
    generateApiTests.set(false)
    generateModelTests.set(false)
    generateApiDocumentation.set(false)
    generateModelDocumentation.set(false)
}

tasks.jacocoTestReport {
    reports {
        xml.required.set(true)
    }
    classDirectories.setFrom(
        files(classDirectories.files.map {
            fileTree(it) {
                exclude("com/api_football/**", "at/rueckgr/reactions/**", "at/rueckgr/rocketchat/archive/**")
            }
        })
    )
}

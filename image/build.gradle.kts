/*
 * QALIPSIS
 * Copyright (C) 2025 AERIS IT Solutions GmbH
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */

plugins {
    kotlin("jvm")
    id("com.github.jk1.dependency-license-report")
    id("org.graalvm.buildtools.native")
    id("qalipsis-native-test")
}

description = "QALIPSIS Docker image with all the plugins"

val pluginPlatformVersion = project.property("pluginPlatformVersion") as String

repositories {
    mavenLocal()
    if (pluginPlatformVersion.endsWith("-SNAPSHOT")) {
        maven {
            name = "QALIPSIS OSS Snapshots"
            url = uri("https://maven.qalipsis.com/repository/oss-snapshots")
            content {
                includeGroup("io.qalipsis")
            }
        }
    }
    mavenCentral()
}

kotlin {
    jvmToolchain(25)
}

/**
 * The JMS plugin and its bundle, which is added on its own.
 */
val JMS_PLUGINS = setOf("qalipsis-plugin-jms", "qalipsis-plugin-jms-bundle")

/**
 * Libraries copied into the image: the QALIPSIS runtime, all the plugins and the clients of the brokers of the
 * Jakarta messaging plugin.
 */
val imageLibraries = configurations.create("imageLibraries") {
    isCanBeConsumed = false
    isCanBeResolved = true
}

// The libraries of the image are the ones of its native executable.
configurations.runtimeOnly {
    extendsFrom(imageLibraries)
}

dependencies {
    imageLibraries(platform(project(":qalipsis-platform")))
    listOf("qalipsis-runtime", "qalipsis-head", "qalipsis-factory", "qalipsis-webapp").forEach {
        imageLibraries("io.qalipsis:$it")
    }
    // The JMS plugin is replaced by its bundle, whose relocated javax clients live beside the Jakarta ones.
    rootProject.subprojects.filter { it.name.startsWith("qalipsis-plugin-") && it.name !in JMS_PLUGINS }.forEach {
        imageLibraries(project(it.path))
    }
    imageLibraries(project(":qalipsis-plugin-jms-bundle", "shadowRuntimeElements"))
    // The Jakarta clients of the brokers. The IBM MQ clients are proprietary and cannot be redistributed.
    imageLibraries("org.apache.activemq:activemq-client-jakarta")
    // Same version as the javax client: they share their core client, whose group differs in the version of Micronaut.
    imageLibraries("org.apache.activemq:artemis-jakarta-client") {
        version { strictly(project.property("artemisClientVersion") as String) }
    }
    imageLibraries("org.apache.qpid:qpid-jms-client")
    imageLibraries("com.amazonaws:amazon-sqs-java-messaging-lib")

    testImplementation(platform("io.qalipsis:qalipsis-plugin-platform:$pluginPlatformVersion"))
    testImplementation("io.qalipsis:qalipsis-test")
    testImplementation(testFixtures("io.qalipsis:qalipsis-runtime"))
    testImplementation("org.testcontainers:testcontainers")
    testImplementation("org.testcontainers:testcontainers-kafka")
    // Since Gradle 9, the JUnit Platform launcher is no longer provided by Gradle.
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

/**
 * Memory of the native compiler, which would take by default most of the one of the machine.
 */
val builderMemory = providers.gradleProperty("nativeBuilderMemory").orElse("12g")

/**
 * Compiles faster a less optimized executable, to verify it.
 */
val isQuickBuild = providers.gradleProperty("nativeQuickBuild").map(String::toBoolean).orElse(false)

graalvmNative {
    // GraalVM is the one of GRAALVM_HOME, not one provisioned by the toolchains.
    toolchainDetection.set(false)
    metadataRepository {
        enabled.set(true)
    }
    binaries.named("main") {
        imageName.set("qalipsis")
        mainClass.set("io.qalipsis.runtime.Qalipsis")
        quickBuild.set(isQuickBuild)
        jvmArgs.add("-Xmx${builderMemory.get()}")
        // Executable on any CPU of the architecture, not only on the one of the build machine.
        buildArgs.add("-march=compatibility")
        buildArgs.addAll("-H:+UnlockExperimentalVMOptions", "-H:+ReportExceptionStackTraces")
    }
}

// The version of the image is the one of the user BOM, which is the version of the QALIPSIS platform.
val imageVersion = rootProject.file("user-bom/project.version").readText().trim().lowercase()
val imageName = providers.gradleProperty("qalipsisImageName").orElse("ghcr.io/qalipsis/qalipsis")
val baseImageTag = providers.gradleProperty("qalipsisBaseImageTag").orElse("snapshot")
val dockerContext = layout.buildDirectory.dir("docker")

val prepareImage = tasks.register<Sync>("prepareImage") {
    group = "docker"
    description = "Stages the Dockerfile and the libraries of the image under build/docker."
    from("src/main/docker")
    into("libs") {
        from(imageLibraries)
    }
    into(dockerContext)
}

val buildImage = tasks.register<Exec>("buildImage") {
    group = "docker"
    description = "Builds the image for the platform of the local Docker engine."
    dependsOn(prepareImage)
    val tag = imageName.map { "$it:$imageVersion" }
    inputs.dir(dockerContext)
    commandLine(
        "docker", "build", "--build-arg", "QALIPSIS_BASE_TAG=${baseImageTag.get()}",
        "--tag", tag.get(), dockerContext.get().asFile.absolutePath
    )
}

tasks.named<Test>("test") {
    useJUnitPlatform()
    exclude("**/*IntegrationTest*")
}

val integrationTest = tasks.register<Test>("integrationTest") {
    group = "verification"
    description = "Runs QALIPSIS from the image built locally."
    dependsOn(buildImage)
    useJUnitPlatform()
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    include("**/*IntegrationTest*")
    exclude("**/*Scenario*.*")
    systemProperty("qalipsis.image", imageName.get() + ":" + imageVersion)
}

val scenariosTest = tasks.register<Test>("scenariosTest") {
    group = "verification"
    description = "Runs scenarios with the libraries of the image."
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    include("**/*Scenario*IntegrationTest.*")
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}

tasks.named<Task>("check") {
    dependsOn(integrationTest, scenariosTest)
}

// The licenses allowed for the plugins, plus the ones of the libraries of the QALIPSIS runtime, as allowed by its own
// license check.
val allowedLicenses = layout.buildDirectory.file("allowed-licenses.json")
val mergeAllowedLicenses = tasks.register("mergeAllowedLicenses") {
    val sources = listOf(rootProject.file("build-config/allowed-licenses.json"), file("allowed-licenses.json"))
    inputs.files(sources)
    outputs.file(allowedLicenses)
    doLast {
        val slurper = groovy.json.JsonSlurper()
        val merged = sources.flatMap { (slurper.parse(it) as Map<*, *>)["allowedLicenses"] as List<*> }
        allowedLicenses.get().asFile.writeText(groovy.json.JsonOutput.toJson(mapOf("allowedLicenses" to merged)))
    }
}

tasks.named("checkLicense") {
    dependsOn(mergeAllowedLicenses)
}

licenseReport {
    configurations = arrayOf(imageLibraries.name)
    allowedLicensesFile = allowedLicenses.get().asFile
    excludes = arrayOf("junit:junit")
    filters = arrayOf<com.github.jk1.license.filter.DependencyFilter>(
        com.github.jk1.license.filter.LicenseBundleNormalizer(
            rootProject.file("build-config/license-normalizer-bundle.json").path,
            true
        )
    )
}

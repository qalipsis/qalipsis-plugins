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
 * Libraries copied into the image: the QALIPSIS runtime, all the plugins and the clients of the brokers of the
 * Jakarta messaging plugin.
 */
/**
 * The JMS plugin and its bundle, which is added on its own.
 */
val JMS_PLUGINS = setOf("qalipsis-plugin-jms", "qalipsis-plugin-jms-bundle")

val imageLibraries = configurations.create("imageLibraries") {
    isCanBeConsumed = false
    isCanBeResolved = true
    // Test library declared at runtime by json-simple (plugins cassandra and sql), useless in the image.
    exclude(group = "junit", module = "junit")
    // Kafka clients use the maintained fork of lz4-java, which provides the capability of the original library
    // used by Cassandra.
    resolutionStrategy.capabilitiesResolution.withCapability("org.lz4:lz4-java") {
        select(candidates.first { (it.id as ModuleComponentIdentifier).group == "at.yawk.lz4" })
    }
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
    imageLibraries("org.apache.activemq:artemis-jakarta-client")
    imageLibraries("org.apache.qpid:qpid-jms-client")
    imageLibraries("com.amazonaws:amazon-sqs-java-messaging-lib")

    testImplementation(platform("io.qalipsis:qalipsis-plugin-platform:$pluginPlatformVersion"))
    testImplementation("io.qalipsis:qalipsis-test")
    testImplementation("org.testcontainers:testcontainers")
    // Since Gradle 9, the JUnit Platform launcher is no longer provided by Gradle.
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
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
    exclude("**/*IntegrationTest*")
    // The image only has integration tests.
    failOnNoDiscoveredTests = false
}

val integrationTest = tasks.register<Test>("integrationTest") {
    group = "verification"
    description = "Runs QALIPSIS from the image built locally."
    dependsOn(buildImage)
    useJUnitPlatform()
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    include("**/*IntegrationTest*")
    systemProperty("qalipsis.image", imageName.get() + ":" + imageVersion)
}

tasks.named<Task>("check") {
    dependsOn(integrationTest)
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

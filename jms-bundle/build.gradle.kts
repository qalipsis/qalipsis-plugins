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


import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import io.qalipsis.gradle.build.FactoryFinderResourceTransformer
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.api.tasks.testing.logging.TestLogEvent

/*
 * The JMS plugin with the javax clients of the brokers relocated into its own packages.
 *
 * The javax and Jakarta clients of ActiveMQ Classic, Artemis, Qpid JMS and Amazon SQS share their class names and cannot
 * be on the same classpath. With the javax clients relocated, the steps jms.* and jakarta.* work side by side, as in
 * the runtimes providing all the plugins (QALIPSIS Cloud, the Docker image). This artifact replaces the plugin: both
 * cannot be on the same classpath.
 */

plugins {
    kotlin("jvm")
    id("qalipsis-publication")
    id("qalipsis-native-test")
    id("com.gradleup.shadow")
    id("com.github.jk1.dependency-license-report")
}

group = "io.qalipsis.plugin"
description = "QALIPSIS plugin for JMS, with the relocated javax clients of ActiveMQ, Artemis, Qpid JMS and Amazon SQS"

val pluginPlatformVersion: String by project
val activeMqClientVersion: String by project
val artemisClientVersion: String by project
val qpidJmsClientVersion: String by project
val amazonSqsMessagingVersion: String by project
val activeMqJakartaClientVersion: String by project
val qpidJmsJakartaClientVersion: String by project
val amazonSqsMessagingJakartaVersion: String by project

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

java {
    withJavadocJar()
    withSourcesJar()
}

val jmsPlugin = project(":qalipsis-plugin-jms")
evaluationDependsOn(jmsPlugin.path)

/**
 * Groups of the dependencies of the clients provided otherwise: QALIPSIS itself, and the JMS API by the plugin.
 */
val PROVIDED_GROUPS = setOf("io.qalipsis", "javax.jms", "jakarta.jms")

/**
 * Root of the packages of the relocated clients.
 */
val shadedPackage = "io.qalipsis.plugins.jms.shaded"

/**
 * The javax clients, with their dependencies; only the clients themselves are relocated into the JAR.
 */
val javaxClientModules = listOf(
    "org.apache.activemq:activemq-client:$activeMqClientVersion",
    "org.apache.activemq:artemis-jms-client:$artemisClientVersion",
    "org.apache.qpid:qpid-jms-client:$qpidJmsClientVersion",
    "com.amazonaws:amazon-sqs-java-messaging-lib:$amazonSqsMessagingVersion"
)
val javaxClients = configurations.create("javaxClients") {
    isCanBeConsumed = false
    isCanBeResolved = true
    // The javax JMS API is provided by the plugin, the other specifications of Geronimo are not used by the clients.
    exclude(group = "org.apache.geronimo.specs")
}

dependencies {
    javaxClients(platform("io.qalipsis:qalipsis-plugin-platform:$pluginPlatformVersion"))
    // The versions are strict, because the platform manages more recent versions that only support Jakarta Messaging.
    javaxClientModules.forEach { javaxClients(it) { version { strictly(it.substringAfterLast(':')) } } }

    // The dependencies of the plugin, which are those of the published artifact.
    listOf("api", "implementation").forEach { configuration ->
        jmsPlugin.configurations[configuration].dependencies.forEach { add("shadow", it.copy()) }
    }

    testImplementation(files(tasks.shadowJar))
    testImplementation(platform("io.qalipsis:qalipsis-plugin-platform:$pluginPlatformVersion"))
    testImplementation("io.qalipsis:qalipsis-test")
    testImplementation(testFixtures("io.qalipsis:qalipsis-runtime"))
    testImplementation("org.testcontainers:testcontainers")
    // The Jakarta clients are the ones of the runtimes, the steps jms.* have to use their own relocated javax clients.
    testImplementation("org.apache.activemq:activemq-client-jakarta:$activeMqJakartaClientVersion")
    testImplementation("org.apache.activemq:artemis-jakarta-client:$artemisClientVersion")
    testImplementation("org.apache.qpid:qpid-jms-client:$qpidJmsJakartaClientVersion")
    testImplementation("com.amazonaws:amazon-sqs-java-messaging-lib:$amazonSqsMessagingJakartaVersion")
    testRuntimeOnly("io.qalipsis:qalipsis-runtime")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testRuntimeOnly("io.qalipsis:qalipsis-head")
    testRuntimeOnly("io.qalipsis:qalipsis-factory")
}

configurations.testImplementation { extendsFrom(configurations.shadow.get()) }

// The direct dependencies of the relocated clients, which are not relocated.
configurations.shadow {
    withDependencies {
        val clients = javaxClientModules.map { it.substringBeforeLast(':') }.toSet()
        javaxClients.incoming.resolutionResult.root.dependencies
            .filterIsInstance<ResolvedDependencyResult>()
            .filter { it.selected.moduleVersion.let { module -> "${module?.group}:${module?.name}" in clients } }
            .flatMap { it.selected.dependencies }
            .filterIsInstance<ResolvedDependencyResult>()
            .filterNot { it.isConstraint || it.resolvedVariant.isPlatform() }
            .mapNotNull { it.selected.moduleVersion }
            .filter { it.group !in PROVIDED_GROUPS }
            .distinct()
            .forEach { add(project.dependencies.create("${it.group}:${it.name}:${it.version}")) }
    }
}

fun ResolvedVariantResult.isPlatform() =
    attributes.getAttribute(Category.CATEGORY_ATTRIBUTE)?.name in setOf(Category.REGULAR_PLATFORM, Category.ENFORCED_PLATFORM)

sourceSets.test {
    // The declarative scenarios of the plugin, run with the relocated clients.
    resources.srcDir(jmsPlugin.file("src/test/resources"))
}

// The module only has the metadata of the native executables as sources: its only JAR is the shadow one.
tasks.named<Jar>("jar") {
    enabled = false
}

val shadowJar = tasks.named<ShadowJar>("shadowJar") {
    archiveClassifier.set("")
    configurations = listOf(javaxClients)
    from(jmsPlugin.tasks.named<Jar>("jar").map { zipTree(it.archiveFile) })
    dependencies {
        exclude { dependency -> "${dependency.moduleGroup}:${dependency.moduleName}" !in javaxClientModules.map { it.substringBeforeLast(':') } }
    }
    exclude("module-info.class", "META-INF/maven/**", "META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")

    // ActiveMQ Classic, except Artemis, whose core client is shared by its javax and Jakarta clients.
    relocate("org.apache.activemq", "$shadedPackage.org.apache.activemq") {
        exclude("org.apache.activemq.artemis.**")
    }
    relocate("META-INF/services/org/apache/activemq", "META-INF/services/${shadedPackage.replace('.', '/')}/org/apache/activemq") {
        exclude("META-INF/services/org/apache/activemq/artemis/**")
    }
    // The classes of the javax client of Artemis; the package org.apache.activemq.artemis.uri is also in its core client.
    listOf("api.jms", "jms", "jndi").forEach {
        relocate("org.apache.activemq.artemis.$it", "$shadedPackage.org.apache.activemq.artemis.$it")
    }
    relocate("org.apache.activemq.artemis.uri", "$shadedPackage.org.apache.activemq.artemis.uri") {
        listOf("AbstractCFSchema", "ConnectionFactoryParser", "InVMSchema", "JGroupsSchema", "JMSConnectionOptions", "TCPSchema", "UDPSchema")
            .forEach { include("org.apache.activemq.artemis.uri.$it*") }
    }
    relocate("org.apache.qpid.jms", "$shadedPackage.org.apache.qpid.jms")
    relocate("META-INF/services/org/apache/qpid/jms", "META-INF/services/${shadedPackage.replace('.', '/')}/org/apache/qpid/jms")
    relocate("com.amazon.sqs.javamessaging", "$shadedPackage.com.amazon.sqs.javamessaging")

    transform(FactoryFinderResourceTransformer(listOf("org/apache/activemq/", "org/apache/qpid/jms/")))
}

tasks.named("assemble") {
    dependsOn(shadowJar)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    testLogging {
        events(TestLogEvent.FAILED, TestLogEvent.STANDARD_ERROR)
        exceptionFormat = TestExceptionFormat.FULL
    }
}

tasks.named<Test>("test") {
    exclude("**/*IntegrationTest*")
    // The bundle only has integration tests.
    failOnNoDiscoveredTests = false
}

val integrationTest = tasks.register<Test>("integrationTest") {
    group = "verification"
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    include("**/*IntegrationTest*")
}

tasks.named("check") {
    dependsOn(integrationTest)
}

// The licenses allowed for the plugins, plus the one of Bouncy Castle, used by the core client of Artemis.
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
    configurations = arrayOf("shadow", javaxClients.name)
    allowedLicensesFile = allowedLicenses.get().asFile
    filters = arrayOf<com.github.jk1.license.filter.DependencyFilter>(
        com.github.jk1.license.filter.LicenseBundleNormalizer(
            rootProject.file("build-config/license-normalizer-bundle.json").path,
            true
        )
    )
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["shadow"])
            artifact(tasks.named("sourcesJar"))
            artifact(tasks.named("javadocJar"))
            pom {
                name.set(project.name)
                description.set(project.description)
                url.set("https://qalipsis.io")
                licenses {
                    license {
                        name.set("Apache License, Version 2.0 (Apache-2.0)")
                        url.set("https://opensource.org/license/apache-2-0")
                    }
                }
                developers {
                    developer {
                        id.set("ericjesse")
                        name.set("Eric Jessé")
                    }
                }
                scm {
                    connection.set("scm:git:https://github.com/qalipsis/qalipsis-plugins.git")
                    url.set("https://github.com/qalipsis/qalipsis-plugins.git/")
                }
            }
        }
    }
}

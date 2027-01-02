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

import org.gradle.api.tasks.testing.logging.TestLogEvent.FAILED
import org.gradle.api.tasks.testing.logging.TestLogEvent.STANDARD_ERROR
import org.gradle.api.tasks.testing.logging.TestLogEvent.STANDARD_OUT

plugins {
    java
    kotlin("jvm")
    id("com.google.devtools.ksp")
    id("io.aeris-consulting.catadioptre")
    kotlin("plugin.allopen")
    id("qalipsis-publication")
    id("qalipsis-native-test")
    id("com.github.jk1.dependency-license-report")
}

apply(plugin = "io.qalipsis.build")

group = "io.qalipsis.plugin"

val testNumCpuCore = project.findProperty("testNumCpuCore") as String?

// ---- QALIPSIS Build Plugin ----

configure<io.qalipsis.gradle.build.QalipsisBuildExtension> {
    metricsReport {
        enabled.set(true)
    }
}

// ---- allOpen ----

/**
 * Annotations of the classes opened by the plugin all-open, to make the AOP of Micronaut possible.
 */
val openAnnotations = listOf(
    "io.micronaut.aop.Around",
    "jakarta.inject.Singleton",
    "io.qalipsis.api.annotations.StepConverter",
    "io.qalipsis.api.annotations.StepDecorator",
    "io.qalipsis.api.annotations.PluginComponent",
    "io.qalipsis.api.annotations.Spec",
    "io.micronaut.validation.Validated"
)

allOpen {
    annotations(openAnnotations)
}

// ---- KSP ----

// As with KAPT, the processors of the main sources also process the tests and test fixtures.
configurations.matching { it.name == "kspTest" || it.name == "kspTestFixtures" }.configureEach {
    extendsFrom(configurations["ksp"])
}

ksp {
    // Micronaut does not see the classes opened by the plugin all-open, unless it knows their annotations.
    arg("kotlin.allopen.annotations", openAnnotations.joinToString("|"))
}

// ---- Repositories ----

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

// ---- Kotlin / Java ----

kotlin {
    javaToolchains {
        jvmToolchain(25)
    }
}

java {
    withJavadocJar()
    withSourcesJar()
}

// Since Gradle 9, the JUnit Platform launcher is no longer provided by Gradle.
dependencies {
    "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
}

// ---- Compile ----

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile> {
    compilerOptions {
        javaParameters = true
        freeCompilerArgs.addAll(
            "-opt-in=kotlinx.coroutines.ExperimentalCoroutinesApi",
            "-opt-in=kotlinx.coroutines.ObsoleteCoroutinesApi",
            "-Xemit-jvm-type-annotations"
        )
    }
}

// ---- Test tasks ----

val test = tasks.named<Test>("test") {
    ignoreFailures = System.getProperty("ignoreUnitTestFailures", "false").toBoolean()
    exclude("**/*IntegrationTest.*", "**/*IntegrationTest$*")
}

val integrationTest = tasks.register<Test>("integrationTest") {
    // Since Gradle 9, a test task registered by the build no longer takes the classes of the test source set by default.
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    this.group = "verification"
    ignoreFailures = System.getProperty("ignoreIntegrationTestFailures", "false").toBoolean()
    include("**/*IntegrationTest*", "**/*IntegrationTest$*", "**/*IntegrationTest.**")
    exclude("**/*Scenario*.*")
}

val scenariosTest = tasks.register<Test>("scenariosTest") {
    // Since Gradle 9, a test task registered by the build no longer takes the classes of the test source set by default.
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    this.group = "verification"
    ignoreFailures = System.getProperty("ignoreIntegrationTestFailures", "false").toBoolean()
    include("**/*Scenario*IntegrationTest.*")
}

tasks.named<Task>("check") {
    dependsOn(test.get(), integrationTest.get(), scenariosTest.get())
}

if (!project.file("src/main/kotlin").isDirectory) {
    project.logger.lifecycle("Disabling publish for ${project.name}")
    tasks.withType<AbstractPublishToMaven> {
        enabled = false
    }
}

tasks.withType<Test> {
    // The test tasks filter the test classes by name: a module may have none of a kind.
    failOnNoDiscoveredTests = false
    // MockK copies the fields of the JDK instances it spies (futures, collections), which the JDK encapsulates.
    jvmArgs("--add-opens=java.base/java.util=ALL-UNNAMED", "--add-opens=java.base/java.util.concurrent=ALL-UNNAMED")
    if (!testNumCpuCore.isNullOrBlank()) {
        project.logger.lifecycle("Running tests of ${project.name} with $testNumCpuCore cores")
        jvmArgs("-XX:ActiveProcessorCount=$testNumCpuCore")
    }
    useJUnitPlatform()
    testLogging {
        events(FAILED, STANDARD_OUT, STANDARD_ERROR)
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL

        debug {
            events(*org.gradle.api.tasks.testing.logging.TestLogEvent.values())
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }

        info {
            events(*org.gradle.api.tasks.testing.logging.TestLogEvent.values())
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }
    }
}

artifacts {
    if (project.plugins.hasPlugin("java-test-fixtures")) {
        archives(tasks.findByName("testFixturesSources") as Jar)
        archives(tasks.findByName("testFixturesJavadoc") as Jar)
        archives(tasks.findByName("testFixturesJar") as Jar)
    }
}

// ---- License Report ----

afterEvaluate {
    licenseReport {
        renderers = arrayOf<com.github.jk1.license.render.ReportRenderer>(
            com.github.jk1.license.render.InventoryHtmlReportRenderer(
                "report.html",
                project.description ?: project.name
            )
        )
        allowedLicensesFile = rootProject.file("build-config/allowed-licenses.json")
        filters = arrayOf<com.github.jk1.license.filter.DependencyFilter>(
            com.github.jk1.license.filter.LicenseBundleNormalizer(
                rootProject.file("build-config/license-normalizer-bundle.json").path,
                true
            )
        )
    }
}

// ---- Publishing ----

afterEvaluate {
    publishing {
        publications {
            create<MavenPublication>("maven") {
                from(components["java"])
                pom {
                    name.set(project.name)
                    description.set(project.description)

                    if (version.toString().endsWith("-SNAPSHOT")) {
                        withXml {
                            asNode().appendNode("distributionManagement").appendNode("repository").apply {
                                appendNode("id", "qalipsis-oss-snapshots")
                                appendNode("name", "QALIPSIS OSS Snapshots")
                                appendNode("url", "https://maven.qalipsis.com/repository/oss-snapshots")
                            }
                        }
                    }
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
}

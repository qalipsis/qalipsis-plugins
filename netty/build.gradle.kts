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

import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    id("qalipsis-plugin")
    // The processor of Micronaut 5 for KSP fails on the steps having arrays of primitives as type arguments
    // (ClassCastException from PrimitiveElement to KotlinClassElement): the main sources remain processed with KAPT.
    kotlin("kapt")
    `java-test-fixtures`
}

description = "QALIPSIS plugin for HTTP, TCP, UDP and MQTT using Netty"

kapt {
    correctErrorTypes = true
    useBuildCache = false
    // Catadioptre runs with KSP.
    includeCompileClasspath = false
}

tasks.withType<KotlinCompile> {
    compilerOptions {
        freeCompilerArgs.add("-opt-in=kotlin.RequiresOptIn")
    }
}

// Only the main sources are processed with KAPT, the tests and test fixtures with KSP.
tasks.matching { it.name.matches(Regex("kapt(GenerateStubs)?Test(Fixtures)?Kotlin")) }.configureEach {
    enabled = false
}

tasks.withType<Test> {
    jvmArgs("-XX:-MaxFDLimit")
    // Enables the search of memory leaks in the Netty buffers when running all tests.
    // Enable only for local execution, not for CI.
    // systemProperties("io.netty.leakDetectionLevel" to "paranoid")
}

val pluginPlatformVersion = project.property("pluginPlatformVersion") as String

dependencies {
    implementation(platform("io.qalipsis:qalipsis-plugin-platform:${pluginPlatformVersion}"))

    implementation("tools.jackson.module:jackson-module-kotlin")
    implementation("tools.jackson.dataformat:jackson-dataformat-xml")
    implementation("io.netty:netty-transport-native-epoll::linux-x86_64")
    implementation("io.netty:netty-transport-native-epoll::linux-aarch_64")
    implementation("io.netty:netty-transport-native-kqueue::osx-x86_64")
    implementation("io.netty:netty-transport-native-kqueue::osx-aarch_64")
    implementation("com.github.ben-manes.caffeine:caffeine")
    implementation("com.google.guava:guava")

    compileOnly("io.aeris-consulting:catadioptre-annotations")
    compileOnly("io.micronaut:micronaut-runtime")
    compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-core")

    api("io.qalipsis:qalipsis-api-common")
    api("io.qalipsis:qalipsis-api-dsl")
    api("io.qalipsis:qalipsis-api-scenario-descriptor")
    api("io.netty:netty-handler")
    api("io.netty:netty-handler-proxy")
    api("io.netty:netty-transport")
    api("io.netty:netty-buffer")
    api("io.netty:netty-codec")
    api("io.netty:netty-codec-http")
    api("io.netty:netty-codec-http2")
    api("io.netty:netty-codec-mqtt")

    kapt(platform("io.qalipsis:qalipsis-plugin-platform:${pluginPlatformVersion}"))
    kapt("io.micronaut:micronaut-inject-java")
    kapt("io.qalipsis:qalipsis-api-processors")
    kapt("io.qalipsis:qalipsis-api-dsl")
    kapt("io.qalipsis:qalipsis-api-common")

    testFixturesImplementation(platform("io.qalipsis:qalipsis-plugin-platform:${pluginPlatformVersion}"))
    testFixturesImplementation("io.qalipsis:qalipsis-api-common")
    testFixturesImplementation("tools.jackson.core:jackson-databind")
    testFixturesImplementation("tools.jackson.module:jackson-module-kotlin")
    testFixturesImplementation("io.qalipsis:qalipsis-test")
    testFixturesImplementation("io.netty:netty-handler")
    testFixturesImplementation("io.netty:netty-transport")
    testFixturesImplementation("io.netty:netty-handler-proxy")
    testFixturesImplementation("io.netty:netty-buffer")
    // The examples of Netty are not managed by its BOM: keep the version aligned with the one of Netty.
    testFixturesImplementation("io.netty:netty-example:4.2.22.Final") {
        exclude("io.netty", "netty-tcnative")
    }
    testFixturesImplementation("io.micronaut:micronaut-http-server-netty")
    testFixturesImplementation("io.micronaut.reactor:micronaut-reactor")
    testFixturesImplementation("io.aeris-consulting:catadioptre-kotlin")
    kspTestFixtures(platform("io.qalipsis:qalipsis-plugin-platform:${pluginPlatformVersion}"))
    kspTestFixtures("io.micronaut:micronaut-inject-kotlin")

    testImplementation(platform("io.qalipsis:qalipsis-plugin-platform:${pluginPlatformVersion}"))
    testImplementation("io.qalipsis:qalipsis-test")
    testImplementation("io.qalipsis:qalipsis-api-dsl")
    testImplementation(testFixtures("io.qalipsis:qalipsis-api-dsl"))
    testImplementation(testFixtures("io.qalipsis:qalipsis-api-common"))
    testImplementation(testFixtures("io.qalipsis:qalipsis-runtime"))
    testImplementation("jakarta.annotation:jakarta.annotation-api")
    testImplementation("io.micronaut:micronaut-runtime")
    testImplementation("org.apache.commons:commons-lang3")
    testImplementation("io.aeris-consulting:catadioptre-kotlin")
    testRuntimeOnly("io.qalipsis:qalipsis-runtime")
    testImplementation(testFixtures("io.qalipsis:qalipsis-scenario-descriptor"))
    testRuntimeOnly("io.qalipsis:qalipsis-head")
    testRuntimeOnly("io.qalipsis:qalipsis-factory")

    kspTest(platform("io.qalipsis:qalipsis-plugin-platform:${pluginPlatformVersion}"))
    kspTest("io.micronaut:micronaut-inject-kotlin")
    kspTest("io.qalipsis:qalipsis-api-processors")
}

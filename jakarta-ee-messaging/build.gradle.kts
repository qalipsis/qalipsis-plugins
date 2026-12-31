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
    id("qalipsis-plugin")
    `java-test-fixtures`
}

description = "QALIPSIS plugin for Jakarta"

val pluginPlatformVersion = project.property("pluginPlatformVersion") as String

// Clients of the brokers supported by the declarative scenarios: optional, the users add the one they need.
val activeMqJakartaClientVersion = project.property("activeMqJakartaClientVersion") as String
val artemisClientVersion = project.property("artemisClientVersion") as String
val ibmMqClientVersion = project.property("ibmMqClientVersion") as String
val qpidJmsJakartaClientVersion = project.property("qpidJmsJakartaClientVersion") as String
val amazonSqsMessagingJakartaVersion = project.property("amazonSqsMessagingJakartaVersion") as String
val brokerClients = listOf(
    "org.apache.activemq:activemq-client-jakarta:$activeMqJakartaClientVersion",
    "org.apache.activemq:artemis-jakarta-client:$artemisClientVersion",
    "com.ibm.mq:com.ibm.mq.jakarta.client:$ibmMqClientVersion",
    "org.apache.qpid:qpid-jms-client:$qpidJmsJakartaClientVersion",
    "com.amazonaws:amazon-sqs-java-messaging-lib:$amazonSqsMessagingJakartaVersion"
)

dependencies {
    implementation(platform("io.qalipsis:qalipsis-plugin-platform:${pluginPlatformVersion}"))
    compileOnly("io.micronaut:micronaut-runtime")
    testCompileOnly("org.junit.jupiter:junit-jupiter:5.6.0")

    implementation("tools.jackson.core:jackson-databind")
    implementation("tools.jackson.module:jackson-module-kotlin")

    api("jakarta.jms:jakarta.jms-api:3.1.0")
    api("io.qalipsis:qalipsis-api-common")
    api("io.qalipsis:qalipsis-api-dsl")
    api("io.qalipsis:qalipsis-api-scenario-descriptor")
    brokerClients.forEach { compileOnly(it) }

    ksp(platform("io.qalipsis:qalipsis-plugin-platform:${pluginPlatformVersion}"))
    ksp("io.micronaut:micronaut-inject-kotlin")
    ksp("io.qalipsis:qalipsis-api-processors")
    ksp("io.qalipsis:qalipsis-api-dsl")
    ksp("io.qalipsis:qalipsis-api-common")

    testFixturesImplementation(platform("io.qalipsis:qalipsis-plugin-platform:${pluginPlatformVersion}"))
    testFixturesImplementation("io.qalipsis:qalipsis-api-common")
    testFixturesImplementation("io.qalipsis:qalipsis-test")

    testImplementation(platform("io.qalipsis:qalipsis-plugin-platform:${pluginPlatformVersion}"))
    brokerClients.forEach { testImplementation(it) }
    testImplementation("org.testcontainers:testcontainers")
    testImplementation("io.qalipsis:qalipsis-test")
    testImplementation("io.qalipsis:qalipsis-api-dsl")
    testImplementation(testFixtures("io.qalipsis:qalipsis-api-dsl"))
    testImplementation(testFixtures("io.qalipsis:qalipsis-api-common"))
    testImplementation(testFixtures("io.qalipsis:qalipsis-runtime"))
    testImplementation(testFixtures("io.qalipsis:qalipsis-scenario-descriptor"))
    testImplementation("jakarta.annotation:jakarta.annotation-api")
    testImplementation("io.micronaut:micronaut-runtime")
    testImplementation("io.aeris-consulting:catadioptre-kotlin")
    testRuntimeOnly("io.qalipsis:qalipsis-runtime")
    testRuntimeOnly("io.qalipsis:qalipsis-head")
    testRuntimeOnly("io.qalipsis:qalipsis-factory")

    kspTest(platform("io.qalipsis:qalipsis-plugin-platform:${pluginPlatformVersion}"))
    kspTest("io.micronaut:micronaut-inject-kotlin")
    kspTest("io.qalipsis:qalipsis-api-processors")
}

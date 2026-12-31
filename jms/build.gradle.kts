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

description = "QALIPSIS plugin for JMS"

val pluginPlatformVersion = project.property("pluginPlatformVersion") as String

/*
 * Client libraries of the brokers supported by the connection providers of the declarative scenarios. They are optional:
 * the users add the one of their broker to the classpath of their scenarios.
 */
val activeMqClientVersion = project.property("activeMqClientVersion") as String
val artemisClientVersion = project.property("artemisClientVersion") as String
val qpidJmsClientVersion = project.property("qpidJmsClientVersion") as String
val amazonSqsMessagingVersion = project.property("amazonSqsMessagingVersion") as String
val ibmMqClientVersion = project.property("ibmMqClientVersion") as String
val jmsProviderLibraries = listOf(
    "org.apache.activemq:activemq-client:$activeMqClientVersion",
    "org.apache.activemq:artemis-jms-client:$artemisClientVersion",
    "org.apache.qpid:qpid-jms-client:$qpidJmsClientVersion",
    "com.amazonaws:amazon-sqs-java-messaging-lib:$amazonSqsMessagingVersion",
    "com.ibm.mq:com.ibm.mq.allclient:$ibmMqClientVersion"
)

dependencies {
    implementation(platform("io.qalipsis:qalipsis-plugin-platform:${pluginPlatformVersion}"))
    compileOnly("io.micronaut:micronaut-runtime")

    implementation("tools.jackson.core:jackson-databind")
    implementation("tools.jackson.module:jackson-module-kotlin")

    api("javax.jms:javax.jms-api:2.0.1")
    api("io.qalipsis:qalipsis-api-common")
    api("io.qalipsis:qalipsis-api-dsl")
    api("io.qalipsis:qalipsis-api-scenario-descriptor")
    // The versions are strict, because the platform manages more recent versions that only support Jakarta Messaging.
    jmsProviderLibraries.forEach { library ->
        val pinnedVersion = library.substringAfterLast(':')
        compileOnly(library) { exclude(group = "org.apache.geronimo.specs"); version { strictly(pinnedVersion) } }
        testImplementation(library) { exclude(group = "org.apache.geronimo.specs"); version { strictly(pinnedVersion) } }
    }

    ksp(platform("io.qalipsis:qalipsis-plugin-platform:${pluginPlatformVersion}"))
    ksp("io.micronaut:micronaut-inject-kotlin")
    ksp("io.qalipsis:qalipsis-api-processors")
    ksp("io.qalipsis:qalipsis-api-dsl")
    ksp("io.qalipsis:qalipsis-api-common")

    testFixturesImplementation(platform("io.qalipsis:qalipsis-plugin-platform:${pluginPlatformVersion}"))
    testFixturesImplementation("io.qalipsis:qalipsis-api-common")
    testFixturesImplementation("io.qalipsis:qalipsis-test")

    testImplementation(platform("io.qalipsis:qalipsis-plugin-platform:${pluginPlatformVersion}"))
    testImplementation("org.testcontainers:testcontainers")
    testImplementation("io.qalipsis:qalipsis-test")
    testImplementation("io.qalipsis:qalipsis-api-dsl")
    testImplementation(testFixtures("io.qalipsis:qalipsis-api-dsl"))
    testImplementation(testFixtures("io.qalipsis:qalipsis-api-common"))
    testImplementation(testFixtures("io.qalipsis:qalipsis-runtime"))
    testImplementation("jakarta.annotation:jakarta.annotation-api")
    testImplementation("io.micronaut:micronaut-runtime")
    testImplementation("io.aeris-consulting:catadioptre-kotlin")
    testImplementation(testFixtures("io.qalipsis:qalipsis-scenario-descriptor"))
    testRuntimeOnly("io.qalipsis:qalipsis-runtime")
    testRuntimeOnly("io.qalipsis:qalipsis-head")
    testRuntimeOnly("io.qalipsis:qalipsis-factory")

    kspTest(platform("io.qalipsis:qalipsis-plugin-platform:${pluginPlatformVersion}"))
    kspTest("io.micronaut:micronaut-inject-kotlin")
    kspTest("io.qalipsis:qalipsis-api-processors")
}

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

val pluginPlatformVersion: String by project

/*
 * Client libraries of the brokers supported by the connection providers of the declarative scenarios. They are optional:
 * the users add the one of their broker to the classpath of their scenarios.
 */
val activeMqClassicVersion = "5.19.2"
val artemisVersion = "2.38.0"
val qpidJmsVersion = "1.17.0"
val amazonSqsJmsVersion = "2.0.3"
val ibmMqVersion = "9.4.5.1"
val jmsProviderLibraries = listOf(
    "org.apache.activemq:activemq-client:$activeMqClassicVersion",
    "org.apache.activemq:artemis-jms-client:$artemisVersion",
    "org.apache.qpid:qpid-jms-client:$qpidJmsVersion",
    "com.amazonaws:amazon-sqs-java-messaging-lib:$amazonSqsJmsVersion",
    "com.ibm.mq:com.ibm.mq.allclient:$ibmMqVersion"
)

dependencies {
    implementation(platform("io.qalipsis:qalipsis-plugin-platform:${pluginPlatformVersion}"))
    compileOnly("io.micronaut:micronaut-runtime")

    implementation("com.fasterxml.jackson.core:jackson-databind")
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin")

    api("javax.jms:javax.jms-api:2.0.1")
    api("io.qalipsis:qalipsis-api-common")
    api("io.qalipsis:qalipsis-api-dsl")
    api("io.qalipsis:qalipsis-api-scenario-descriptor")
    jmsProviderLibraries.forEach {
        compileOnly(it) { exclude(group = "org.apache.geronimo.specs") }
        testImplementation(it) { exclude(group = "org.apache.geronimo.specs") }
    }

    kapt(platform("io.qalipsis:qalipsis-plugin-platform:${pluginPlatformVersion}"))
    kapt("io.qalipsis:qalipsis-api-processors")
    kapt("io.qalipsis:qalipsis-api-dsl")
    kapt("io.qalipsis:qalipsis-api-common")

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
    testImplementation("javax.annotation:javax.annotation-api")
    testImplementation("io.micronaut:micronaut-runtime")
    testImplementation("io.aeris-consulting:catadioptre-kotlin")
    testImplementation(testFixtures("io.qalipsis:qalipsis-scenario-descriptor"))
    testRuntimeOnly("io.qalipsis:qalipsis-runtime")
    testRuntimeOnly("io.qalipsis:qalipsis-head")
    testRuntimeOnly("io.qalipsis:qalipsis-factory")

    kaptTest(platform("io.qalipsis:qalipsis-plugin-platform:${pluginPlatformVersion}"))
    kaptTest("io.micronaut:micronaut-inject-java")
    kaptTest("io.qalipsis:qalipsis-api-processors")
}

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

pluginManagement {
    repositories {
        mavenLocal()
        mavenCentral()
        gradlePluginPortal()
    }
}

plugins {
    // Provisions the JDK toolchain of the build when it is not installed locally.
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "qalipsis-plugins"

include("qalipsis-plugin-cassandra")
project(":qalipsis-plugin-cassandra").projectDir = file("cassandra")

include("qalipsis-plugin-elasticsearch")
project(":qalipsis-plugin-elasticsearch").projectDir = file("elasticsearch")

include("qalipsis-plugin-graphite")
project(":qalipsis-plugin-graphite").projectDir = file("graphite")


include("qalipsis-plugin-influxdb")
project(":qalipsis-plugin-influxdb").projectDir = file("influxdb")

include("qalipsis-plugin-jackson")
project(":qalipsis-plugin-jackson").projectDir = file("jackson")

include("qalipsis-plugin-jakarta-ee-messaging")
project(":qalipsis-plugin-jakarta-ee-messaging").projectDir = file("jakarta-ee-messaging")

include("qalipsis-plugin-jms")
project(":qalipsis-plugin-jms").projectDir = file("jms")

include("qalipsis-plugin-jms-bundle")
project(":qalipsis-plugin-jms-bundle").projectDir = file("jms-bundle")

include("qalipsis-plugin-kafka")
project(":qalipsis-plugin-kafka").projectDir = file("kafka")

include("qalipsis-plugin-mail")
project(":qalipsis-plugin-mail").projectDir = file("mail")

include("qalipsis-plugin-mongodb")
project(":qalipsis-plugin-mongodb").projectDir = file("mongodb")

include("qalipsis-plugin-netty")
project(":qalipsis-plugin-netty").projectDir = file("netty")


include("qalipsis-plugin-rabbitmq")
project(":qalipsis-plugin-rabbitmq").projectDir = file("rabbitmq")

include("qalipsis-plugin-redis-lettuce")
project(":qalipsis-plugin-redis-lettuce").projectDir = file("redis-lettuce")

include("qalipsis-plugin-slack")
project(":qalipsis-plugin-slack").projectDir = file("slack")

include("qalipsis-plugin-sql")
project(":qalipsis-plugin-sql").projectDir = file("sql")

include("qalipsis-plugin-timescaledb")
project(":qalipsis-plugin-timescaledb").projectDir = file("timescaledb")

include("qalipsis-platform")
project(":qalipsis-platform").projectDir = file("user-bom")

include("qalipsis-image")
project(":qalipsis-image").projectDir = file("image")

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
    java
}

/**
 * Path of a native executable of QALIPSIS with all the plugins, to run the declarative scenarios with.
 */
val nativeExecutable = providers.gradleProperty("qalipsisNativeExecutable").map { rootProject.file(it).absolutePath }

tasks.register<Test>("nativeScenariosTest") {
    group = "verification"
    description = "Runs the declarative scenarios with the native executable of the property qalipsisNativeExecutable."
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    include("**/*DeclarativeScenarioIntegrationTest.*")
    // The logs of the executable are the only way to understand the failures.
    testLogging.showStandardStreams = true
    systemProperty("qalipsis.native-executable", nativeExecutable.getOrElse(""))
    doFirst {
        require(nativeExecutable.isPresent) { "The property qalipsisNativeExecutable is required" }
    }
}

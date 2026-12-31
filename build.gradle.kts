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

import groovy.lang.Closure
import org.gradle.api.publish.maven.tasks.PublishToMavenRepository
import org.jreleaser.gradle.plugin.tasks.AbstractJReleaserTask
import org.jreleaser.model.Active
import org.jreleaser.model.Signing
import org.jreleaser.model.api.deploy.maven.MavenCentralMavenDeployer

plugins {
    base
    idea
    id("org.jreleaser")
    id("com.palantir.git-version")
}

// KAPT only runs the processors of Micronaut in the JVM of Gradle when it is the one of the toolchain: in a worker
// process, the JavaParser embedded in Gradle hides the one required by Micronaut.
check(JavaVersion.current() >= JavaVersion.VERSION_25) {
    "Gradle has to run with Java 25 or later to build the QALIPSIS plugins, but it runs with Java ${JavaVersion.current()}"
}

group = "io.qalipsis"
description = "QALIPSIS Plugins"

// The bundle of the releases is named after the version of the user BOM, which changes with each official release.
version = file("user-bom/project.version").readText().trim().removeSuffix("-SNAPSHOT")

tasks.withType<Wrapper> {
    distributionType = Wrapper.DistributionType.BIN
    gradleVersion = "9.9.4"
}

allprojects {
    if (!project.gradle.startParameter.isOffline) {
        configurations.configureEach {
            resolutionStrategy.cacheChangingModulesFor(0, TimeUnit.SECONDS)
            resolutionStrategy.cacheDynamicVersionsFor(0, TimeUnit.SECONDS)
        }
    }

    // TODO Add the --write-locks flag to the release process.
    if (!version.toString().endsWith("-SNAPSHOT")) {
        dependencyLocking.lockAllConfigurations()
    }
}

// ---- Deployment of the releases to Maven Central ----

val pluginPlatformVersion = project.property("pluginPlatformVersion") as String
@Suppress("UNCHECKED_CAST")
val versionDetails = extra["versionDetails"] as Closure<com.palantir.gradle.gitversion.VersionDetails>
val currentGitBranch = versionDetails().branchName ?: ""
val deployReleases = currentGitBranch == "main" && !pluginPlatformVersion.endsWith("-SNAPSHOT")
if (!deployReleases) {
    logger.lifecycle("Maven Central deploy disabled for branch '$currentGitBranch' and platform $pluginPlatformVersion")
}

// The modules stage here their release versions that are higher than the ones on Maven Central.
val stagingDirectory = layout.buildDirectory.dir("staging-deploy")

val cleanStagingDirectory = tasks.register<Delete>("cleanStagingDirectory") {
    description = "Removes the releases staged by a previous build"
    delete(stagingDirectory)
}

subprojects {
    tasks.withType<PublishToMavenRepository>().configureEach {
        dependsOn(cleanStagingDirectory)
    }
}

tasks.withType<AbstractJReleaserTask>().configureEach {
    mustRunAfter(subprojects.map { it.tasks.withType<PublishToMavenRepository>() })
    onlyIf("there are versions to release") { stagingDirectory.get().asFile.isDirectory }
}

jreleaser {
    gitRootSearch.set(true)

    release {
        // At least one enabled release provider is mandatory, so let's use Github and disable
        // all the options.
        github {
            skipRelease.set(true)
            skipTag.set(true)
            uploadAssets.set(Active.NEVER)
            token.set("dummy")
        }
    }

    if (findProperty("qalipsis.sign") != "false") {
        signing {
            active.set(Active.ALWAYS)
            mode.set(Signing.Mode.MEMORY)
            armored = true
        }
    }

    deploy {
        maven {
            mavenCentral {
                register("qalipsis-releases") {
                    active.set(if (deployReleases) Active.RELEASE_PRERELEASE else Active.NEVER)
                    namespace.set("io.qalipsis")
                    applyMavenCentralRules.set(true)
                    stage.set(MavenCentralMavenDeployer.Stage.UPLOAD)
                    stagingRepository(stagingDirectory.get().asFile.path)
                }
            }
        }
    }
}

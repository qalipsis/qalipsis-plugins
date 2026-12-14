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

import io.qalipsis.gradle.build.isSnapshot
import io.qalipsis.gradle.build.skipPublicationOfReleasedVersion
import org.jreleaser.gradle.plugin.tasks.AbstractJReleaserTask
import org.jreleaser.model.Active
import org.jreleaser.model.Signing

/*
 * Publication of a module: the release versions are staged in the root project, which deploys them all to Maven Central
 * in a single bundle. The snapshots are staged in the module and deployed from it to the QALIPSIS repository.
 */

plugins {
    `maven-publish`
    id("org.jreleaser")
}

version = file("project.version").readText().trim()

val stagingProject = if (isSnapshot) project else rootProject
val stagingDirectory = stagingProject.layout.buildDirectory.dir("staging-deploy")

publishing {
    repositories {
        maven {
            // Local repository to store the artifacts before they are deployed by JReleaser.
            name = "PreRelease"
            setUrl(stagingDirectory)
        }
    }
}

skipPublicationOfReleasedVersion()

tasks.withType<AbstractJReleaserTask>().configureEach {
    mustRunAfter(tasks.withType<PublishToMavenRepository>())
    onlyIf("the releases are deployed by the root project") { isSnapshot }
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
            nexus2 {
                register("qalipsis-snapshots") {
                    active.set(Active.SNAPSHOT)
                    // Here we are using our own repository, because the maven central snapshot repo
                    // is too often not available.
                    url.set("https://maven.qalipsis.com/repository/oss-snapshots/")
                    snapshotUrl.set("https://maven.qalipsis.com/repository/oss-snapshots/")
                    applyMavenCentralRules.set(true)
                    verifyPom.set(false)
                    snapshotSupported.set(true)
                    closeRepository.set(true)
                    releaseRepository.set(true)
                    stagingRepository(stagingDirectory.get().asFile.path)
                }
            }
        }
    }
}

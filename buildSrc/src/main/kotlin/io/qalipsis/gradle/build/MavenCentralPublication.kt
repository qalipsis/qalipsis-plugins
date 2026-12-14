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

package io.qalipsis.gradle.build

import org.apache.maven.artifact.versioning.ComparableVersion
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.publish.maven.tasks.PublishToMavenRepository
import org.w3c.dom.Element
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection.HTTP_NOT_FOUND
import java.net.HttpURLConnection.HTTP_OK
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import javax.xml.parsers.DocumentBuilderFactory

private const val MAVEN_CENTRAL_URL = "https://repo1.maven.org/maven2"

private const val SNAPSHOT_SUFFIX = "-SNAPSHOT"

private val MAVEN_CENTRAL_TIMEOUT = Duration.ofSeconds(20)

/**
 * Whether the current version of the project is a snapshot.
 */
val Project.isSnapshot: Boolean
    get() = version.toString().endsWith(SNAPSHOT_SUFFIX)

/**
 * Only stages a release version of the project when it is higher than all the ones on Maven Central, because a single
 * version already released makes Maven Central refuse the whole bundle. Snapshot versions are always staged.
 *
 * Maven Central is only queried when a publication task is about to run.
 */
fun Project.skipPublicationOfReleasedVersion() {
    if (!isSnapshot) {
        val toRelease by lazy { isHigherThanReleasedVersions() }
        tasks.withType(PublishToMavenRepository::class.java).configureEach {
            onlyIf("the version is higher than the ones on Maven Central") { toRelease }
        }
    }
}

private fun Project.isHigherThanReleasedVersions(): Boolean {
    val latest = releasedVersions("$group", name).maxByOrNull(::ComparableVersion)
    return isHigherVersion("$version", latest).also { higher ->
        if (higher) {
            logger.lifecycle("$group:$name:$version is released, the latest version on Maven Central is ${latest ?: "none"}")
        } else {
            logger.lifecycle("$group:$name:$version is skipped, the latest version on Maven Central is $latest")
        }
    }
}

internal fun isHigherVersion(version: String, latest: String?): Boolean =
    latest == null || ComparableVersion(version) > ComparableVersion(latest)

/**
 * Returns the versions of the artifact on the Maven repository, or an empty list when it was never released. Any other
 * answer fails the build: the content of the bundle cannot be decided without the released versions.
 */
internal fun releasedVersions(group: String, artifact: String, repositoryUrl: String = MAVEN_CENTRAL_URL): List<String> {
    val url = "$repositoryUrl/${group.replace('.', '/')}/$artifact/maven-metadata.xml"
    val response = try {
        val request = HttpRequest.newBuilder(URI.create(url)).timeout(MAVEN_CENTRAL_TIMEOUT).build()
        HttpClient.newBuilder().connectTimeout(MAVEN_CENTRAL_TIMEOUT).build()
            .send(request, HttpResponse.BodyHandlers.ofInputStream())
    } catch (e: IOException) {
        throw GradleException("The released versions could not be read from $url", e)
    }
    return response.body().use { body ->
        when (response.statusCode()) {
            HTTP_OK -> parseVersions(body)
            HTTP_NOT_FOUND -> emptyList()
            else -> throw GradleException("The released versions could not be read from $url: HTTP ${response.statusCode()}")
        }
    }
}

private fun parseVersions(metadata: InputStream): List<String> {
    val versions = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(metadata)
        .getElementsByTagName("version")
    return (0 until versions.length).map { (versions.item(it) as Element).textContent.trim() }
}

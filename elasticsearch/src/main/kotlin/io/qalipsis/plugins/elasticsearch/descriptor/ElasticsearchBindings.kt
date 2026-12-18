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

package io.qalipsis.plugins.elasticsearch.descriptor

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.databind.json.JsonMapper
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import io.qalipsis.api.annotations.PluginComponent
import io.qalipsis.api.context.StepContext
import io.qalipsis.api.scenario.descriptor.AliasCategory
import io.qalipsis.api.scenario.descriptor.AliasProvider
import io.qalipsis.api.scenario.descriptor.BindingContext
import io.qalipsis.api.scenario.descriptor.DescriptorNode
import io.qalipsis.api.scenario.descriptor.ObjectNode
import io.qalipsis.api.scenario.descriptor.PropertiesBuilder
import io.qalipsis.api.scenario.descriptor.StepAnchor
import io.qalipsis.api.scenario.descriptor.expression.EvaluationScope
import io.qalipsis.api.scenario.descriptor.expression.StepContextView
import io.qalipsis.api.scenario.descriptor.value
import io.qalipsis.api.steps.StepSpecification
import org.apache.http.HttpHeaders
import org.apache.http.HttpHost
import org.apache.http.auth.AuthScope
import org.apache.http.auth.UsernamePasswordCredentials
import org.apache.http.conn.ssl.NoopHostnameVerifier
import org.apache.http.conn.ssl.TrustAllStrategy
import org.apache.http.impl.client.BasicCredentialsProvider
import org.apache.http.message.BasicHeader
import org.apache.http.ssl.SSLContextBuilder
import org.elasticsearch.client.RestClient
import kotlin.reflect.KClass

internal const val NAMESPACE = "elasticsearch"
internal const val CLIENT = "client"
internal const val INDEX = "index"
internal const val QUERY = "query"
internal const val QUERY_PARAMETERS = "queryParameters"
internal const val DESERIALIZE = "deserialize"
internal const val FULL_DOCUMENT = "fullDocument"
private const val HOSTS = "hosts"
private const val USERNAME = "username"
private const val PASSWORD = "password"
private const val API_KEY = "apiKey"
private const val PATH_PREFIX = "pathPrefix"
private const val TLS = "tls"
private const val DISABLE_CERTIFICATE_VERIFICATION = "disableCertificateVerification"
private const val DEFAULT_HOST = "http://localhost:9200"
private const val API_KEY_SCHEME = "ApiKey"
private const val MASK = "****"

/**
 * Variables that the templates of the searches, multi-gets and saves can use.
 */
internal val VARIABLES = setOf(EvaluationScope.INPUT, EvaluationScope.CONTEXT)

/**
 * Types into which the documents read from Elasticsearch are deserialized.
 */
internal val DOCUMENT_TYPE = AliasCategory("Elasticsearch document type", KClass::class)

/**
 * Mapper converting the queries and documents written as objects in the scenarios into JSON.
 */
internal val JSON: JsonMapper = JsonMapper.builder()
    .addModule(JavaTimeModule())
    .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
    .build()

/**
 * Aliases of the types of the documents read from Elasticsearch.
 */
@PluginComponent
internal class ElasticsearchDocumentTypeAliasProvider : AliasProvider<KClass<*>> {

    override val category = DOCUMENT_TYPE

    override val aliases = mapOf<String, KClass<*>>(
        "map" to Map::class,
        "jsonNode" to JsonNode::class
    )
}

/**
 * Factory of the [RestClient] of the steps, created from the settings written in the declarative scenarios.
 *
 * @property hosts URLs of the nodes of the cluster, such as `http://localhost:9200`
 * @property username user for the basic authentication, together with [password]
 * @property password password for the basic authentication
 * @property apiKey encoded API key, sent in the header `Authorization: ApiKey <apiKey>`
 * @property pathPrefix prefix of the paths of all the requests, when Elasticsearch is behind a proxy
 * @property disableCertificateVerification trusts all the certificates and host names of the HTTPS hosts
 */
internal data class DeclaredRestClient(
    val hosts: List<String> = listOf(DEFAULT_HOST),
    val username: String? = null,
    val password: String? = null,
    val apiKey: String? = null,
    val pathPrefix: String? = null,
    val disableCertificateVerification: Boolean = false
) : () -> RestClient {

    override fun invoke(): RestClient {
        val builder = RestClient.builder(*hosts.map(HttpHost::create).toTypedArray())
        pathPrefix?.let(builder::setPathPrefix)
        apiKey?.let { builder.setDefaultHeaders(arrayOf(BasicHeader(HttpHeaders.AUTHORIZATION, "$API_KEY_SCHEME $it"))) }
        builder.setHttpClientConfigCallback { httpClient ->
            username?.let {
                httpClient.setDefaultCredentialsProvider(BasicCredentialsProvider().apply {
                    setCredentials(AuthScope.ANY, UsernamePasswordCredentials(it, password))
                })
            }
            if (disableCertificateVerification) {
                httpClient.setSSLContext(SSLContextBuilder.create().loadTrustMaterial(TrustAllStrategy.INSTANCE).build())
                    .setSSLHostnameVerifier(NoopHostnameVerifier.INSTANCE)
            }
            httpClient
        }
        return builder.build()
    }

    // The credentials are not displayed, in case the settings are logged.
    override fun toString() = "DeclaredRestClient(hosts=$hosts, username=$username, password=${password?.let { MASK }}, " +
            "apiKey=${apiKey?.let { MASK }}, pathPrefix=$pathPrefix, disableCertificateVerification=$disableCertificateVerification)"
}

internal fun PropertiesBuilder.clientProperty() = obj(CLIENT, "Connection to the Elasticsearch cluster") {
    values(HOSTS, String::class, "URLs of the nodes, such as http://localhost:9200, defaults to http://localhost:9200")
    value(USERNAME, String::class, "User for the basic authentication, together with password, defaults to none")
    value(PASSWORD, String::class, "Password for the basic authentication, preferably as {{ secret('...') }}, defaults to none")
    value(API_KEY, String::class, "Encoded API key, preferably as {{ secret('...') }}, exclusive with username, defaults to none")
    value(PATH_PREFIX, String::class, "Prefix of the paths of all the requests, such as /elasticsearch, defaults to none")
    obj(TLS, "Options of the HTTPS connections") {
        value(
            DISABLE_CERTIFICATE_VERIFICATION, Boolean::class,
            "Trusts all the certificates and host names, only for test environments, defaults to false"
        )
    }
}

internal fun PropertiesBuilder.documentTypeProperties() {
    value(DESERIALIZE, String::class, "Type of the documents: map or jsonNode, defaults to map")
    value(
        FULL_DOCUMENT, Boolean::class,
        "Provides the complete documents with their metadata, instead of their source only, defaults to false"
    )
}

/**
 * Returns the type of the documents declared in `deserialize`, [Map] by default.
 */
@Suppress("UNCHECKED_CAST")
internal fun BindingContext.documentType(node: ObjectNode): KClass<Any> =
    (node[DESERIALIZE]?.let { alias(DOCUMENT_TYPE, it) } ?: Map::class) as KClass<Any>

/**
 * Creates the factory of [RestClient] written in the [node], completing the settings of [current] when it was declared
 * as well, for example in the defaults of the scenario.
 */
internal fun BindingContext.restClient(current: (() -> RestClient)?, node: DescriptorNode): DeclaredRestClient {
    val client = node.asObject()
    val base = current as? DeclaredRestClient ?: DeclaredRestClient()
    val settings = base.copy(
        hosts = client[HOSTS]?.let { hosts -> hosts.asList().items.map { host(it) } } ?: base.hosts,
        username = value<String>(client, USERNAME) ?: base.username,
        password = value<String>(client, PASSWORD) ?: base.password,
        apiKey = value<String>(client, API_KEY) ?: base.apiKey,
        pathPrefix = value<String>(client, PATH_PREFIX) ?: base.pathPrefix,
        disableCertificateVerification = client[TLS]?.asObject()
            ?.let { value<Boolean>(it, DISABLE_CERTIFICATE_VERIFICATION) } ?: base.disableCertificateVerification
    )
    when {
        settings.username != null && settings.password == null ->
            throw client.error("The property '$PASSWORD' is required with '$USERNAME'")

        settings.password != null && settings.username == null ->
            throw client.error("The property '$USERNAME' is required with '$PASSWORD'")

        settings.username != null && settings.apiKey != null ->
            throw client.error("The properties '$USERNAME' and '$API_KEY' cannot be used together")
    }
    return settings
}

/**
 * Reads the URL of a host, verifying that it is valid.
 */
private fun BindingContext.host(node: DescriptorNode): String = value<String>(node).also {
    try {
        HttpHost.create(it)
    } catch (e: IllegalArgumentException) {
        throw node.error("The host '$it' is not a valid URL", e)
    }
}

/**
 * Converts a query or a document written as an object into JSON, keeping a text as it is.
 */
internal fun json(value: Any?): String = value as? String ?: JSON.writeValueAsString(value)

/**
 * Converts the evaluated query parameters into texts, failing with the [name] of the property when they are not a map.
 */
internal fun parameters(value: Any?, name: String): Map<String, String?> =
    (value as? Map<*, *> ?: throw IllegalArgumentException("The value of '$name' should be a map"))
        .entries.associate { (key, value) -> "$key" to value?.toString() }

/**
 * Converts an evaluated index or list of indices into a list of names.
 */
internal fun indices(value: Any?): List<String> = when (value) {
    is Collection<*> -> value.map { "$it" }
    else -> listOf("$value")
}

@Suppress("UNCHECKED_CAST")
internal fun StepAnchor.previous() = (this as StepAnchor.Next).previous as StepSpecification<*, Any?, *>

/**
 * Creates the values of the variables `input` and `context` of the templates.
 */
internal fun StepContext<*, *>.scope(input: Any?) =
    EvaluationScope(input, mapOf(EvaluationScope.CONTEXT to StepContextView(this)))

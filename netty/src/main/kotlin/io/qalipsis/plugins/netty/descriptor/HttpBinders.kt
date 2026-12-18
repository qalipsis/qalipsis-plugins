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

package io.qalipsis.plugins.netty.descriptor

import io.qalipsis.api.annotations.PluginComponent
import io.qalipsis.api.scenario.ScenarioSpecification
import io.qalipsis.api.scenario.descriptor.BindingContext
import io.qalipsis.api.scenario.descriptor.ObjectNode
import io.qalipsis.api.scenario.descriptor.Placement
import io.qalipsis.api.scenario.descriptor.PropertiesBuilder
import io.qalipsis.api.scenario.descriptor.PropertiesBuilder.Companion.MONITORING
import io.qalipsis.api.scenario.descriptor.StepAnchor
import io.qalipsis.api.scenario.descriptor.StepBinder
import io.qalipsis.api.scenario.descriptor.atLeast
import io.qalipsis.api.scenario.descriptor.properties
import io.qalipsis.api.scenario.descriptor.value
import io.qalipsis.api.steps.StepSpecification
import io.qalipsis.plugins.netty.descriptor.DeclaredHttpRequest.Companion.request
import io.qalipsis.plugins.netty.descriptor.DeclaredHttpRequest.Companion.requestProperty
import io.qalipsis.plugins.netty.http.spec.HttpClientConfiguration
import io.qalipsis.plugins.netty.http.spec.HttpClientStepSpecification
import io.qalipsis.plugins.netty.http.spec.HttpProxyType
import io.qalipsis.plugins.netty.http.spec.HttpVersion
import io.qalipsis.plugins.netty.http.spec.closeHttp
import io.qalipsis.plugins.netty.http.spec.http
import io.qalipsis.plugins.netty.http.spec.httpWith
import io.qalipsis.plugins.netty.netty
import java.nio.charset.Charset
import kotlin.reflect.KClass

private const val URL = "url"
private const val VERSION = "version"
private const val CHARSET = "charset"
private const val MAX_CONTENT_LENGTH = "maxContentLength"
private const val INFLATE = "inflate"
private const val FOLLOW_REDIRECTIONS = "followRedirections"
private const val MAX_REDIRECTIONS = "maxRedirections"

/**
 * Declares the options of an HTTP connection, used by the steps and by the defaults.
 */
internal fun PropertiesBuilder.httpConnectionProperties() {
    value(URL, String::class, "URL of the server, its path being the prefix of the relative URIs, defaults to http://localhost")
    value(VERSION, HttpVersion::class, "Version of HTTP, defaults to HTTP_1_1")
    socketProperties()
    proxyProperty(HttpProxyType.HTTP)
    value(CHARSET, String::class, "Charset of the texts, defaults to UTF-8")
    value(MAX_CONTENT_LENGTH, Int::class, "Maximal size of a response in bytes, defaults to 1048576")
    value(INFLATE, Boolean::class, "Accepts and inflates the compressed responses, defaults to false")
    value(FOLLOW_REDIRECTIONS, Boolean::class, "Follows the redirections, defaults to false")
    value(MAX_REDIRECTIONS, Int::class, "Maximal number of redirections to follow, defaults to 10")
}

internal fun BindingContext.bindHttpConnection(configuration: HttpClientConfiguration, node: ObjectNode) {
    value<String>(node, URL)?.let { configuration.url(it) }
    value<HttpVersion>(node, VERSION)?.let { configuration.version = it }
    bindSocket(configuration, node)
    node[PROXY]?.asObject()?.let { proxy ->
        configuration.proxy {
            value<HttpProxyType>(proxy, "type")?.let { type = it }
            address(value<String>(proxy.required(HOST)), port(proxy))
            credentials(proxy)?.let { (username, password) -> authenticate(username, password) }
        }
    }
    value<String>(node, CHARSET)?.let { configuration.charset(charset(node, it)) }
    atLeast(node, MAX_CONTENT_LENGTH, 1)?.let { configuration.maxContentLength(it) }
    if (value<Boolean>(node, INFLATE) == true) configuration.inflate()
    val maxRedirections = atLeast(node, MAX_REDIRECTIONS, 1)
    when {
        maxRedirections != null -> configuration.followRedirections(maxRedirections)
        value<Boolean>(node, FOLLOW_REDIRECTIONS) == true -> configuration.followRedirections()
    }
}

private fun charset(node: ObjectNode, name: String): Charset = runCatching { Charset.forName(name) }
    .getOrElse { throw node.required(CHARSET).error("The charset '$name' is not supported") }

/**
 * Binder of the step `netty.http`, which connects to an HTTP server and sends a request, see [http].
 *
 * ```yaml
 * - netty.http:
 *     name: my-http
 *     connect: { url: "{{ config('target.url') }}", version: HTTP_2_0, pool: { size: 10 } }
 *     request:
 *       method: POST
 *       uri: /orders
 *       body: { id: "{{ input.id }}", quantity: 2 }
 *     deserialize: json
 * - verify: input.response.statusCode == 200 && input.response.body.accepted
 * ```
 *
 * The output is the result of the request, with the response under `response`.
 */
@PluginComponent
internal class HttpBinder : StepBinder {

    override val type = "netty.http"

    override val placement = Placement.BOTH

    override val properties = properties {
        obj(CONNECT, "Connection to the HTTP server, on top of the defaults 'httpConnection'") {
            httpConnectionProperties()
        }
        requestProperty(required = true)
        deserializeProperty()
        monitoring()
    }

    @Suppress("UNCHECKED_CAST")
    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> {
        val request = context.request(node.required(REQUEST))
        val configuration: HttpClientStepSpecification<Any?, String>.() -> Unit = {
            node[CONNECT]?.let { connection -> connect { context.bindHttpConnection(this, connection.asObject()) } }
            request { stepContext, input -> request.create(this, stepContext.scope(input)) }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
        val step = when (anchor) {
            is StepAnchor.Root -> (anchor.scenario as ScenarioSpecification).netty()
                .http(configuration as HttpClientStepSpecification<Unit, String>.() -> Unit)
            is StepAnchor.Next -> (anchor.previous as StepSpecification<*, Any?, *>).netty().http(configuration)
        }
        return context.bodyType(node)?.let { step.deserialize(it as KClass<Any>) } ?: step
    }
}

/**
 * Binder of the step `netty.httpWith`, which sends a request with the connection of a previous `netty.http` step,
 * see [httpWith].
 *
 * ```yaml
 * - netty.httpWith:
 *     step: my-http
 *     request: { method: GET, uri: "/orders/{{ input.response.body.id }}" }
 * ```
 */
@PluginComponent
internal class HttpWithBinder : StepBinder {

    override val type = "netty.httpWith"

    override val placement = Placement.NEXT

    override val properties = properties {
        value(STEP, String::class, "Name of the netty.http step whose connection is used", required = true)
        requestProperty(required = true)
        deserializeProperty()
        monitoring()
    }

    @Suppress("UNCHECKED_CAST")
    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> {
        val request = context.request(node.required(REQUEST))
        val step = ((anchor as StepAnchor.Next).previous as StepSpecification<*, Any?, *>).netty()
            .httpWith(context.stepReference(node.required(STEP))) {
                request { stepContext, input -> request.create(this, stepContext.scope(input)) }
                node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
            }
        return context.bodyType(node)?.let { step.deserialize(it as KClass<Any>) } ?: step
    }
}

/**
 * Binder of the step `netty.closeHttp`, which closes the connection of a previous `netty.http` step once the minion
 * is done, see [closeHttp].
 *
 * ```yaml
 * - netty.closeHttp: my-http
 * ```
 */
@PluginComponent
internal class CloseHttpBinder : StepBinder {

    override val type = "netty.closeHttp"

    override val placement = Placement.NEXT

    override val properties = properties {
        value(STEP, String::class, "Name of the netty.http step whose connection is closed", required = true, shorthand = true)
    }

    @Suppress("UNCHECKED_CAST")
    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> =
        ((anchor as StepAnchor.Next).previous as StepSpecification<*, Any?, *>).netty()
            .closeHttp(context.stepReference(node.required(STEP)))
}

private const val DESERIALIZE = "deserialize"

private val BODY_TYPES = mapOf("string" to String::class, "json" to Any::class, "bytes" to ByteArray::class)

private fun PropertiesBuilder.deserializeProperty() =
    value(DESERIALIZE, String::class, "Type of the body of the response: string, json or bytes, defaults to string")

/**
 * Returns the type into which the body of the response is converted, `null` when it is not set.
 */
private fun BindingContext.bodyType(node: ObjectNode): KClass<*>? = value<String>(node, DESERIALIZE)?.let { name ->
    BODY_TYPES[name.lowercase()]
        ?: throw node.required(DESERIALIZE).error("The type '$name' is unknown, expected: ${BODY_TYPES.keys.joinToString()}")
}

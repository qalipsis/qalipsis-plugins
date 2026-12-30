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

import com.fasterxml.jackson.databind.ObjectMapper
import io.netty.handler.codec.http.HttpMethod
import io.qalipsis.api.scenario.descriptor.BindingContext
import io.qalipsis.api.scenario.descriptor.DescriptorNode
import io.qalipsis.api.scenario.descriptor.ObjectNode
import io.qalipsis.api.scenario.descriptor.PropertiesBuilder
import io.qalipsis.api.scenario.descriptor.expression.EvaluationScope
import io.qalipsis.api.scenario.descriptor.expression.Expression
import io.qalipsis.api.scenario.descriptor.properties
import io.qalipsis.api.scenario.descriptor.value
import io.qalipsis.plugins.netty.http.HttpRequestBuilder
import io.qalipsis.plugins.netty.http.request.FormOrMultipartHttpRequest
import io.qalipsis.plugins.netty.http.request.HttpRequest
import io.qalipsis.plugins.netty.http.request.SimpleHttpRequest
import java.util.Base64

/**
 * Kind of HTTP request of a declarative scenario.
 */
internal enum class HttpRequestKind {
    SIMPLE, FORM, MULTIPART
}

/**
 * HTTP request written in a declarative scenario, whose parts are evaluated for each execution of the step.
 *
 * ```yaml
 * request:
 *   method: POST
 *   uri: /orders/{{ input.id }}
 *   headers: { Authorization: "Bearer {{ secret('token') }}" }
 *   body: { id: "{{ input.id }}", quantity: 2 }
 * ```
 */
internal class DeclaredHttpRequest(
    private val kind: HttpRequestKind,
    private val method: HttpMethod,
    private val uri: Expression<Any?>,
    private val headers: Expression<Any?>?,
    private val parameters: Expression<Any?>?,
    private val body: Expression<Any?>?,
    private val base64Body: Expression<Any?>?,
    private val contentType: Expression<Any?>?,
    private val fields: Expression<Any?>?,
    private val parts: List<DeclaredPart>
) {

    fun create(builder: HttpRequestBuilder, scope: EvaluationScope): HttpRequest<*> {
        val uri = uri.evaluate(scope).toString()
        val request: HttpRequest<*> = when (kind) {
            HttpRequestKind.SIMPLE -> builder.simple(method, uri).also { withBody(it, scope) }
            HttpRequestKind.FORM -> builder.form(method, uri).also { withFields(it, scope) }
            HttpRequestKind.MULTIPART -> builder.multipart(method, uri).also { withFields(it, scope) }
        }
        headers?.evaluate(scope)?.let { mapOf(it) }?.forEach { (name, value) -> value?.let { request.addHeader(name, it.toString()) } }
        parameters?.evaluate(scope)?.let { mapOf(it) }?.forEach { (name, value) ->
            (value as? Collection<*> ?: listOfNotNull(value)).forEach { request.addParameter(name, it.toString()) }
        }
        return request
    }

    /**
     * Sets the body: a text as is, an object or a list in JSON, or bytes written in base64.
     */
    private fun withBody(request: SimpleHttpRequest, scope: EvaluationScope) {
        val contentType = contentType?.evaluate(scope)?.toString()
        base64Body?.evaluate(scope)?.let { request.body(Base64.getDecoder().decode(it.toString()), contentType) }
        when (val value = body?.evaluate(scope)) {
            null -> contentType?.let { if (base64Body == null) request.contentType(it) }
            is CharSequence -> request.body(value, contentType)
            else -> request.body(JSON.writeValueAsString(value), contentType ?: JSON_CONTENT_TYPE)
        }
    }

    private fun withFields(request: FormOrMultipartHttpRequest, scope: EvaluationScope) {
        fields?.evaluate(scope)?.let { mapOf(it) }?.forEach { (name, value) -> request.addAttribute(name, value?.toString().orEmpty()) }
        parts.forEach { it.addTo(request, scope) }
    }

    private fun mapOf(value: Any): Map<String, Any?> =
        (value as? Map<*, *> ?: throw IllegalArgumentException("An object is expected, but was $value"))
            .entries.associate { (key, value) -> key.toString() to value }

    /**
     * File of a multipart request, whose content is a text or bytes written in base64.
     */
    class DeclaredPart(
        private val name: String,
        private val filename: String,
        private val content: Expression<Any?>?,
        private val base64: Expression<Any?>?,
        private val contentType: String?
    ) {

        fun addTo(request: FormOrMultipartHttpRequest, scope: EvaluationScope) {
            val bytes = base64?.evaluate(scope)?.let { Base64.getDecoder().decode(it.toString()) }
                ?: content?.evaluate(scope)?.toString()?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
            request.addFileUpload(
                name, filename, bytes,
                contentType = contentType ?: if (base64 != null) "application/octet-stream" else "text/plain",
                charset = Charsets.UTF_8
            )
        }
    }

    companion object {

        private const val KIND = "kind"
        private const val METHOD = "method"
        private const val URI = "uri"
        private const val HEADERS = "headers"
        private const val PARAMETERS = "parameters"
        private const val BODY = "body"
        private const val BASE64_BODY = "base64Body"
        private const val CONTENT_TYPE = "contentType"
        private const val FIELDS = "fields"
        private const val PARTS = "parts"
        private const val JSON_CONTENT_TYPE = "application/json"

        private val JSON = ObjectMapper()

        private val PARTS_DECLARATION = properties {
            value("name", String::class, "Name of the field of the part", required = true)
            value("filename", String::class, "Name of the file", required = true)
            template("content", "Text content of the file")
            template("base64", "Binary content of the file, in base64")
            value(CONTENT_TYPE, String::class, "Content type, defaults to text/plain, or application/octet-stream in base64")
        }

        private val REQUEST_PROPERTIES: PropertiesBuilder.() -> Unit = {
            value(KIND, HttpRequestKind::class, "Kind of request: simple, form or multipart, defaults to simple")
            value(METHOD, String::class, "HTTP method, defaults to GET")
            template(URI, "URI, absolute or relative to the URL of the connection", required = true, shorthand = true)
            template(HEADERS, "Headers by name")
            template(PARAMETERS, "Query parameters by name: a value or a list of values")
            template(BODY, "Body of a simple request: a text, or an object or a list sent in JSON")
            template(BASE64_BODY, "Binary body of a simple request, in base64")
            template(CONTENT_TYPE, "Content type of the body, defaults to application/json for an object or a list")
            template(FIELDS, "Fields of a form or multipart request, by name")
            objects(PARTS, "Files of a multipart request", PARTS_DECLARATION)
        }

        private val REQUEST_DECLARATION = properties(REQUEST_PROPERTIES)

        /**
         * Declares the request, whose short form is the URI of a GET request.
         */
        fun PropertiesBuilder.requestProperty(required: Boolean) =
            obj(REQUEST, "HTTP request, or its URI for a GET", required, REQUEST_PROPERTIES)

        fun BindingContext.request(declaration: DescriptorNode, variables: Set<String> = VARIABLES): DeclaredHttpRequest {
            val node = REQUEST_DECLARATION.normalize(declaration)
            val kind = value<HttpRequestKind>(node, KIND) ?: HttpRequestKind.SIMPLE
            verifyKind(node, kind)
            return DeclaredHttpRequest(
                kind = kind,
                method = method(node),
                uri = template(node.required(URI), variables),
                headers = node[HEADERS]?.let { template(it, variables) },
                parameters = node[PARAMETERS]?.let { template(it, variables) },
                body = node[BODY]?.let { template(it, variables) },
                base64Body = node[BASE64_BODY]?.let { template(it, variables) },
                contentType = node[CONTENT_TYPE]?.let { template(it, variables) },
                fields = node[FIELDS]?.let { template(it, variables) },
                parts = node[PARTS]?.let { PARTS_DECLARATION.itemsOf(it) }.orEmpty().map { part(it, variables) }
            )
        }

        /**
         * Verifies that the content of the request matches its kind.
         */
        private fun verifyKind(node: ObjectNode, kind: HttpRequestKind) {
            val refused = when (kind) {
                HttpRequestKind.SIMPLE -> listOf(FIELDS, PARTS)
                HttpRequestKind.FORM -> listOf(BODY, BASE64_BODY, PARTS)
                HttpRequestKind.MULTIPART -> listOf(BODY, BASE64_BODY)
            }
            refused.firstOrNull { it in node.fields }?.let {
                throw node.errorOn(it, "The property '$it' is not supported by a request of kind ${kind.name.lowercase()}")
            }
            if (BODY in node.fields && BASE64_BODY in node.fields) {
                throw node.errorOn(BASE64_BODY, "The properties '$BODY' and '$BASE64_BODY' cannot be used together")
            }
        }

        private fun BindingContext.method(node: ObjectNode): HttpMethod = value<String>(node, METHOD)?.let { text ->
            HttpMethod.valueOf(text.uppercase()).takeIf { it.name() in METHODS }
                ?: throw node.required(METHOD).error("The HTTP method '$text' is unknown, expected: ${METHODS.joinToString()}")
        } ?: HttpMethod.GET

        private fun BindingContext.part(node: ObjectNode, variables: Set<String>): DeclaredPart {
            if ("content" in node.fields && "base64" in node.fields) {
                throw node.errorOn("base64", "The properties 'content' and 'base64' cannot be used together")
            }
            return DeclaredPart(
                name = value(node.required("name")),
                filename = value(node.required("filename")),
                content = node["content"]?.let { template(it, variables) },
                base64 = node["base64"]?.let { template(it, variables) },
                contentType = value<String>(node, CONTENT_TYPE)
            )
        }

        private val METHODS = listOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS", "TRACE", "CONNECT")
    }
}

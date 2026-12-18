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

import assertk.all
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.doesNotContain
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNotInstanceOf
import assertk.assertions.isTrue
import assertk.assertions.messageContains
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.json.JsonMapper
import io.mockk.every
import io.mockk.mockk
import io.qalipsis.api.context.StepContext
import io.qalipsis.api.scenario.descriptor.DescriptorException
import io.qalipsis.api.steps.StepMonitoringConfiguration
import io.qalipsis.api.steps.StepSpecification
import io.qalipsis.core.scenario.descriptor.TestAssembler
import io.qalipsis.plugins.elasticsearch.Document
import io.qalipsis.plugins.elasticsearch.mget.ElasticsearchMultiGetStepSpecificationImpl
import io.qalipsis.plugins.elasticsearch.mget.MultiGetQueryBuilderImpl
import io.qalipsis.plugins.elasticsearch.poll.ElasticsearchPollStepSpecificationImpl
import io.qalipsis.plugins.elasticsearch.save.ElasticsearchSaveStepSpecificationImpl
import io.qalipsis.plugins.elasticsearch.search.ElasticsearchSearchStepSpecificationImpl
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.time.Duration

/**
 * Verifies the binding of the Elasticsearch steps written in declarative scenarios.
 */
internal class ElasticsearchBindersTest {

    private val context = mockk<StepContext<*, *>>(relaxed = true) {
        every { minionId } returns "minion-1"
    }

    @Test
    fun `should bind a poll step with all its options and the credentials as secrets`() {
        val step = assembler.assemble(
            load = """
            - elasticsearch.poll:
                client:
                  hosts: [ "https://es1:9200", "https://es2:9200" ]
                  username: elastic
                  password: "{{ secret('espassword') }}"
                  pathPrefix: /es
                  tls: { disableCertificateVerification: true }
                index: [ building-moves, other-moves ]
                query: { query: { term: { action: IN } }, size: 2, sort: [ timestamp, username ] }
                queryParameters: { routing: alice }
                pollDelay: 500ms
                flatten: true
                deserialize: jsonNode
                fullDocument: true
                monitoring: { events: false, meters: true }
            """.trimIndent()
        ).rootSteps.single() as ElasticsearchPollStepSpecificationImpl

        assertThat(step).all {
            transform { it.client }.isEqualTo(
                DeclaredRestClient(
                    hosts = listOf("https://es1:9200", "https://es2:9200"), username = "elastic", password = "s3cr3t",
                    pathPrefix = "/es", disableCertificateVerification = true
                )
            )
            transform { it.indices }.containsExactly("building-moves", "other-moves")
            transform { it.queryFactory() }
                .isEqualTo("""{"query":{"term":{"action":"IN"}},"size":2,"sort":["timestamp","username"]}""")
            transform { it.queryParameters }.isEqualTo(mapOf("routing" to "alice"))
            transform { it.pollDelay }.isEqualTo(Duration.ofMillis(500))
            transform { it.flattenOutput }.isTrue()
            transform { it.convertFullDocument }.isTrue()
            transform { it.targetClass }.isEqualTo(JsonNode::class)
            transform { it.monitoringConfig }.isEqualTo(StepMonitoringConfiguration(events = false, meters = true))
        }
    }

    @Test
    fun `should complete the client of the poll step with the defaults of the scenario`() {
        val step = assembler.assemble(
            scenario = "defaults: { elasticsearch: { client: { hosts: [ \"http://es:9200\" ], apiKey: \"{{ secret('esapikey') }}\" }, " +
                    "monitoring: { events: false, meters: false } } }",
            load = """
            - elasticsearch.poll:
                client: { pathPrefix: /search }
                query: '{"query":{"match_all":{}},"sort":"timestamp"}'
                pollDelay: 1s
            """.trimIndent()
        ).rootSteps.single() as ElasticsearchPollStepSpecificationImpl

        assertThat(step).all {
            transform { it.client }.isEqualTo(DeclaredRestClient(hosts = listOf("http://es:9200"), apiKey = "k3y", pathPrefix = "/search"))
            transform { it.indices }.containsExactly("_all")
            transform { it.queryFactory() }.isEqualTo("""{"query":{"match_all":{}},"sort":"timestamp"}""")
            transform { it.flattenOutput }.isFalse()
            transform { it.convertFullDocument }.isFalse()
            transform { it.targetClass }.isEqualTo(Map::class)
            transform { it.monitoringConfig }.isEqualTo(StepMonitoringConfiguration(events = false, meters = false))
        }
    }

    @Test
    fun `should bind a search step with the index, query and parameters as templates`() = runTest {
        val step = next<ElasticsearchSearchStepSpecificationImpl<Any?>>(
            """
            - elasticsearch.search:
                client: { hosts: [ "http://es:9200" ] }
                index: "{{ input.index }}"
                query: { query: { term: { username: "{{ input.username }}" } }, sort: [ timestamp ] }
                queryParameters: { routing: "{{ context.minionId }}", size: "{{ input.size }}" }
                fetchAll: true
                deserialize: map
                monitoring: { events: true, meters: false }
            """
        )
        val input = mapOf("index" to "building-moves", "username" to "alice", "size" to 3)

        assertThat(step).all {
            transform { it.client }.isEqualTo(DeclaredRestClient(hosts = listOf("http://es:9200")))
            transform { it.fetchAll }.isTrue()
            transform { it.targetClass }.isEqualTo(Map::class)
            transform { it.convertFullDocument }.isFalse()
            transform { it.monitoringConfig }.isEqualTo(StepMonitoringConfiguration(events = true, meters = false))
        }
        assertThat(step.indicesFactory(context, input)).containsExactly("building-moves")
        assertThat(step.queryFactory(context, input)).isEqualTo("""{"query":{"term":{"username":"alice"}},"sort":["timestamp"]}""")
        assertThat(step.paramsFactory(context, input)).isEqualTo(mapOf("routing" to "minion-1", "size" to "3"))
    }

    @Test
    fun `should bind a search step with a list of indices and a text query`() = runTest {
        val step = next<ElasticsearchSearchStepSpecificationImpl<Any?>>(
            """
            - elasticsearch.search:
                index: [ moves, "{{ input }}" ]
                query: '{"query":{"match_all":{}}}'
            """
        )

        assertThat(step.client).isNotInstanceOf(DeclaredRestClient::class)
        assertThat(step.fetchAll).isFalse()
        assertThat(step.indicesFactory(context, "others")).containsExactly("moves", "others")
        assertThat(step.queryFactory(context, "others")).isEqualTo("""{"query":{"match_all":{}}}""")
    }

    @Test
    fun `should bind a multi-get step creating a document for each item`() = runTest {
        val step = next<ElasticsearchMultiGetStepSpecificationImpl<Any?>>(
            """
            - elasticsearch.mget:
                client: { hosts: [ "http://es:9200" ] }
                forEach: input.ids
                as: id
                record: { index: moves, id: "{{ id }}", routing: "{{ input.user }}", sourceInclude: [ username ] }
                queryParameters: { realtime: "true" }
                fullDocument: true
            """
        )
        val input = mapOf("ids" to listOf("a", 2), "user" to "alice")

        assertThat(step.convertFullDocument).isTrue()
        assertThat(step.targetClass).isEqualTo(Map::class)
        assertThat(step.paramsFactory(context, input)).isEqualTo(mapOf("realtime" to "true"))
        assertThat(multiGetQuery(step, input)).isEqualTo(
            """{"docs":[{"_index":"moves","_id":"a","_routing":"alice","_source":{"include":["username"]}},""" +
                    """{"_index":"moves","_id":"2","_routing":"alice","_source":{"include":["username"]}}]}"""
        )
    }

    @Test
    fun `should bind a multi-get step with a literal list of documents`() = runTest {
        val step = next<ElasticsearchMultiGetStepSpecificationImpl<Any?>>(
            """
            - elasticsearch.mget:
                records:
                  - { index: moves, id: "{{ input }}", type: _doc, source: false, storedFields: [ username ] }
                  - { index: others, id: b, sourceExclude: [ timestamp ] }
            """
        )

        assertThat(multiGetQuery(step, "a")).isEqualTo(
            """{"docs":[{"_index":"moves","_id":"a","_type":"_doc","_stored_fields":["username"],"_source":false},""" +
                    """{"_index":"others","_id":"b","_source":{"exclude":["timestamp"]}}]}"""
        )
    }

    @Test
    fun `should bind a save step with a literal list of documents`() = runTest {
        val step = next<ElasticsearchSaveStepSpecificationImpl<Any?>>(
            """
            - elasticsearch.save:
                client: { hosts: [ "http://es:9200" ], username: elastic, password: "{{ secret('espassword') }}" }
                records:
                  - { index: moves, id: "{{ input.id }}", source: { username: "{{ input.user }}", count: 2 } }
                  - { index: "{{ input.index }}", type: move, source: '{"username":"bob"}' }
                keepResponse: true
                monitoring: { events: true, meters: false }
            """
        )
        val input = mapOf("id" to 12, "user" to "alice", "index" to "others")

        assertThat(step).all {
            transform { it.client }.isEqualTo(DeclaredRestClient(listOf("http://es:9200"), "elastic", "s3cr3t"))
            transform { it.keepResponse }.isTrue()
            transform { it.monitoringConfig }.isEqualTo(StepMonitoringConfiguration(events = true, meters = false))
        }
        assertThat(step.documentsFactory(context, input)).containsExactly(
            Document("moves", "_doc", "12", """{"username":"alice","count":2}"""),
            Document("others", "move", null, """{"username":"bob"}""")
        )
    }

    @Test
    fun `should bind a save step creating a document for each item with the defaults of the scenario`() = runTest {
        val step = next<ElasticsearchSaveStepSpecificationImpl<Any?>>(
            """
            - elasticsearch.save:
                forEach: input
                record: { index: moves, source: { username: "{{ item }}" } }
            """,
            scenario = "defaults: { elasticsearch: { client: { hosts: [ \"http://es:9200\" ] } } }"
        )

        assertThat(step.client).isEqualTo(DeclaredRestClient(hosts = listOf("http://es:9200")))
        assertThat(step.keepResponse).isFalse()
        assertThat(step.documentsFactory(context, listOf("alice", "bob"))).containsExactly(
            Document("moves", "_doc", null, """{"username":"alice"}"""),
            Document("moves", "_doc", null, """{"username":"bob"}""")
        )
    }

    @Test
    fun `should build the REST client and hide the credentials`() {
        val settings = DeclaredRestClient(
            hosts = listOf("https://es1:9200", "http://es2:9201"), username = "elastic", password = "s3cr3t",
            pathPrefix = "/es", disableCertificateVerification = true
        )

        settings().use { client ->
            assertThat(client.nodes.map { it.host.toURI() }).containsExactly("https://es1:9200", "http://es2:9201")
        }
        DeclaredRestClient(apiKey = "k3y")().use { client ->
            assertThat(client.nodes.map { it.host.toURI() }).containsExactly("http://localhost:9200")
        }
        assertThat(settings.toString()).doesNotContain("s3cr3t")
    }

    @Test
    fun `should refuse a query parameters template not creating a map when executing the search`() = runTest {
        val step = next<ElasticsearchSearchStepSpecificationImpl<Any?>>("- elasticsearch.search: { queryParameters: \"{{ input }}\" }")

        assertFailure { step.paramsFactory(context, "a") }.messageContains("The value of 'queryParameters' should be a map")
    }

    @ParameterizedTest
    @MethodSource("errors")
    fun `should refuse a wrong usage with its location`(load: String, message: String) {
        val exception = assertThrows<DescriptorException> { assembler.assemble(load = load.trimIndent()) }

        assertThat(exception.message).isEqualTo("test.yaml:$message")
    }

    private suspend fun multiGetQuery(step: ElasticsearchMultiGetStepSpecificationImpl<Any?>, input: Any?): String {
        val builder = MultiGetQueryBuilderImpl()
        step.queryFactory(builder, context, input)
        val root = JSON_MAPPER.createObjectNode()
        builder.toJson(root)
        return JSON_MAPPER.writeValueAsString(root)
    }

    /**
     * Binds a step following a root step returning a constant.
     */
    @Suppress("UNCHECKED_CAST")
    private fun <T : StepSpecification<*, *, *>> next(load: String, scenario: String = ""): T =
        assembler.assemble(scenario = scenario, load = "- returns: { value: 1 }\n${load.trimIndent()}")
            .rootSteps.single().nextSteps.single() as T

    companion object {

        private val JSON_MAPPER = JsonMapper()

        private lateinit var assembler: TestAssembler

        @BeforeAll
        @JvmStatic
        fun start() {
            assembler = TestAssembler("qalipsis.secrets.espassword" to "s3cr3t", "qalipsis.secrets.esapikey" to "k3y")
        }

        @AfterAll
        @JvmStatic
        fun close() {
            assembler.close()
        }

        private const val POLL = "- elasticsearch.poll:\n    pollDelay: 1s\n"

        private const val NEXT = "- returns: { value: 1 }\n"

        @JvmStatic
        fun errors() = listOf(
            Arguments.of("- elasticsearch.poll: { index: [ moves ] }", "5:23: The property 'pollDelay' is missing"),
            Arguments.of("$POLL    deserialize: xml", "7:18: The Elasticsearch document type 'xml' is unknown, expected: map, jsonNode"),
            Arguments.of(
                "$POLL    query: { query: { term: { action: \"{{ input }}\" } } }",
                "7:12: The value has to be known when the scenario is loaded, it cannot depend on the input, the context or a random value"
            ),
            Arguments.of("$POLL    client: { hosts: [ \"http://\" ] }", "7:24: The host 'http://' is not a valid URL"),
            Arguments.of("$POLL    client: { username: elastic }", "7:13: The property 'password' is required with 'username'"),
            Arguments.of("$POLL    client: { password: secret }", "7:13: The property 'username' is required with 'password'"),
            Arguments.of(
                "$POLL    client: { username: elastic, password: secret, apiKey: key }",
                "7:13: The properties 'username' and 'apiKey' cannot be used together"
            ),
            Arguments.of("$NEXT- elasticsearch.save: { keepResponse: true }", "6:23: One of the properties records, forEach is expected"),
            Arguments.of("$NEXT- elasticsearch.save: { records: [ { index: moves } ] }", "6:36: The property 'source' is missing"),
            Arguments.of("$NEXT- elasticsearch.mget: { forEach: input, record: { index: moves } }", "6:49: The property 'id' is missing")
        )
    }
}

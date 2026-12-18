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


package io.qalipsis.plugins.jackson.descriptor

import assertk.all
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.isTrue
import io.qalipsis.api.scenario.descriptor.DescriptorException
import io.qalipsis.core.scenario.descriptor.TestAssembler
import io.qalipsis.plugins.jackson.csv.CsvColumnConfiguration
import io.qalipsis.plugins.jackson.csv.CsvColumnType
import io.qalipsis.plugins.jackson.csv.CsvReaderStepSpecification
import io.qalipsis.plugins.jackson.json.JsonReaderStepSpecification
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.net.URL
import java.nio.file.Path

/**
 * Verifies the binding of the Jackson steps written in declarative scenarios.
 */
internal class JacksonBindersTest {

    @Test
    fun `should bind a CSV to map step with all its options`() {
        val step = assembler.assemble(
            load = """
            - jackson.csvToMap:
                classpath: /test.csv
                encoding: ISO-8859-1
                lineSeparator: "\r\n"
                columnSeparator: ";"
                quoteChar: "'"
                escapeChar: E
                allowComments: true
                header:
                  withHeader: true
                  skipFirstDataRow: true
                  columns:
                    - first
                    - { name: second, type: Double, ignoreError: true, defaultValue: "-1.5" }
                    - { index: 3, name: fourth, type: string, trim: true, array: true, listSeparator: "," }
            """.trimIndent()
        ).rootSteps.single()

        assertThat(step).isInstanceOf<CsvReaderStepSpecification<*>>().all {
            transform { it.targetClass }.isEqualTo(Map::class)
            transform { it.sourceConfiguration.url }.isEqualTo(javaClass.classLoader.getResource("test.csv"))
            transform { it.sourceConfiguration.encoding }.isEqualTo(Charsets.ISO_8859_1)
            transform { it.parsingConfiguration }.all {
                transform { it.lineSeparator }.isEqualTo("\r\n")
                transform { listOf(it.columnSeparator, it.quoteChar, it.escapeChar) }.isEqualTo(listOf(';', '\'', 'E'))
                transform { it.allowComments }.isTrue()
            }
            transform { it.headerConfiguration.withHeader to it.headerConfiguration.skipFirstDataRow }.isEqualTo(true to true)
            transform { it.headerConfiguration.columns }.containsExactly(
                CsvColumnConfiguration<String?>(0, "first", CsvColumnType.NULLABLE_STRING),
                CsvColumnConfiguration(1, "second", CsvColumnType.DOUBLE, trim = true, ignoreError = true, defaultValue = -1.5),
                null,
                CsvColumnConfiguration<String>(3, "fourth", CsvColumnType.STRING, trim = true, isArray = true, listSeparator = ",")
            )
        }
    }

    @Test
    fun `should bind a CSV to list step after another step`() {
        val step = assembler.assemble(
            load = """
            - pipe:
            - jackson.csvToList:
                file: data/test.csv
                header: { columns: [ { index: 1, type: integer } ] }
            """.trimIndent()
        ).rootSteps.single().nextSteps.single()

        assertThat(step).isInstanceOf<CsvReaderStepSpecification<*>>().all {
            transform { it.targetClass }.isEqualTo(List::class)
            transform { it.sourceConfiguration.url }.isEqualTo(Path.of("data/test.csv").toUri().toURL())
            transform { it.headerConfiguration.columns }.containsExactly(
                null, CsvColumnConfiguration<Int>(1, "field-1", CsvColumnType.INTEGER, trim = true)
            )
        }
    }

    @Test
    fun `should bind a JSON to map step`() {
        val step = assembler.assemble(
            load = "- jackson.jsonToMap: { url: \"https://example.com/users.json\", encoding: UTF-16 }"
        ).rootSteps.single()

        assertThat(step).isInstanceOf<JsonReaderStepSpecification<*>>().all {
            transform { it.targetClass }.isEqualTo(Map::class)
            transform { it.sourceConfiguration.url }.isNotNull().isEqualTo(URL("https://example.com/users.json"))
            transform { it.sourceConfiguration.encoding }.isEqualTo(Charsets.UTF_16)
        }
    }

    @ParameterizedTest
    @MethodSource("errors")
    fun `should refuse a wrong usage with its location`(load: String, message: String) {
        val exception = assertThrows<DescriptorException> { assembler.assemble(load = load.trimIndent()) }

        assertThat(exception.message).isEqualTo("test.yaml:$message")
    }

    companion object {

        private lateinit var assembler: TestAssembler

        @BeforeAll
        @JvmStatic
        fun start() {
            assembler = TestAssembler()
        }

        @AfterAll
        @JvmStatic
        fun close() {
            assembler.close()
        }

        @JvmStatic
        fun errors() = listOf(
            Arguments.of(
                "- jackson.jsonToMap: { file: a.json, classpath: a.json }",
                "5:22: Exactly one of file, classpath, url is expected"
            ),
            Arguments.of(
                "- jackson.jsonToMap: { encoding: UTF-8 }",
                "5:22: Exactly one of file, classpath, url is expected"
            ),
            Arguments.of(
                "- jackson.jsonToMap: { file: a.json, encoding: EBCDIC-XYZ }",
                "5:48: The charset 'EBCDIC-XYZ' is not supported"
            ),
            Arguments.of(
                "- jackson.csvToMap: { file: a.csv, columnSeparator: ';;' }",
                "5:53: The value of 'columnSeparator' should be a single character"
            ),
            Arguments.of(
                "- jackson.csvToList:\n    file: a.csv\n    header: { columns: [ { name: a, type: date } ] }",
                "7:43: The type 'date' is unknown, expected: nullableString, string, nullableInteger, integer, " +
                        "nullableBigInteger, bigInteger, nullableDouble, double, nullableBigDecimal, bigDecimal, nullableLong, long, " +
                        "nullableFloat, float, nullableBoolean, boolean"
            ),
            Arguments.of(
                "- jackson.csvToList:\n    file: a.csv\n    header: { columns: [ { trim: true } ] }",
                "7:26: The name or the index of the column is expected"
            )
        )
    }
}

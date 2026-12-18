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
package io.qalipsis.plugins.cassandra

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import com.datastax.oss.driver.api.core.type.DataType
import com.datastax.oss.driver.api.core.type.DataTypes
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.math.BigDecimal
import java.math.BigInteger
import java.time.Instant

internal class CqlValuesTest {

    @ParameterizedTest
    @MethodSource("conversions")
    fun `should convert a number into the Java type of the CQL type`(value: Number, type: DataType, expected: Any) {
        assertThat(toCqlValue(value, type)).isEqualTo(expected)
    }

    @Test
    fun `should keep the values that are not numbers or have no conversion`() {
        val text = "Car #1"

        assertThat(toCqlValue(text, DataTypes.INT)).isSameInstanceAs(text)
        assertThat(toCqlValue(12L, DataTypes.TEXT)).isEqualTo(12L)
        assertThat(toCqlValue(null, DataTypes.INT)).isNull()
    }

    companion object {

        @JvmStatic
        fun conversions() = listOf(
            Arguments.of(42L, DataTypes.INT, 42),
            Arguments.of(42, DataTypes.BIGINT, 42L),
            Arguments.of(42, DataTypes.COUNTER, 42L),
            Arguments.of(42L, DataTypes.SMALLINT, 42.toShort()),
            Arguments.of(42L, DataTypes.TINYINT, 42.toByte()),
            Arguments.of(1.5, DataTypes.FLOAT, 1.5F),
            Arguments.of(2L, DataTypes.DOUBLE, 2.0),
            Arguments.of(1.25, DataTypes.DECIMAL, BigDecimal("1.25")),
            Arguments.of(123L, DataTypes.VARINT, BigInteger.valueOf(123)),
            Arguments.of(1_000L, DataTypes.TIMESTAMP, Instant.ofEpochMilli(1_000))
        )
    }
}

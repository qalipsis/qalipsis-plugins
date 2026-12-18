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

import com.datastax.oss.driver.api.core.cql.BoundStatement
import com.datastax.oss.driver.api.core.cql.PreparedStatement
import com.datastax.oss.driver.api.core.type.DataType
import com.datastax.oss.driver.api.core.type.DataTypes
import java.math.BigDecimal
import java.time.Instant

/**
 * Conversions of the numbers into the Java type that the driver expects for a CQL type.
 */
private val NUMBER_CONVERSIONS: Map<DataType, (Number) -> Any> = mapOf(
    DataTypes.INT to Number::toInt,
    DataTypes.BIGINT to Number::toLong,
    DataTypes.COUNTER to Number::toLong,
    DataTypes.SMALLINT to { it.toInt().toShort() },
    DataTypes.TINYINT to { it.toInt().toByte() },
    DataTypes.FLOAT to Number::toFloat,
    DataTypes.DOUBLE to Number::toDouble,
    DataTypes.DECIMAL to { BigDecimal(it.toString()) },
    DataTypes.VARINT to { BigDecimal(it.toString()).toBigIntegerExact() },
    DataTypes.TIMESTAMP to { Instant.ofEpochMilli(it.toLong()) }
)

/**
 * Binds the [values] to the variables of the statement, converting the numbers into the type of their variable: the
 * driver refuses for example a [Long] for an `int`, while the expressions of the declarative scenarios only create
 * [Long]s and [Double]s.
 */
internal fun PreparedStatement.bindConverted(values: List<Any?>): BoundStatement {
    val variables = variableDefinitions
    return bind(*values.mapIndexed { index, value ->
        if (index < variables.size()) toCqlValue(value, variables[index].type) else value
    }.toTypedArray())
}

/**
 * Converts a number into the Java type of the CQL [type], leaving any other value unchanged.
 */
internal fun toCqlValue(value: Any?, type: DataType): Any? =
    (value as? Number)?.let { number -> NUMBER_CONVERSIONS[type]?.invoke(number) } ?: value

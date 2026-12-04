/*
 * QALIPSIS
 * Copyright (C) 2026 AERIS IT Solutions GmbH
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

package io.qalipsis.plugins.jackson.json

import io.qalipsis.api.annotations.StepConverter
import io.qalipsis.api.steps.StepCreationContext
import io.qalipsis.api.steps.StepSpecification
import io.qalipsis.api.steps.StepSpecificationConverter

/**
 * [StepSpecificationConverter] from [DejsonizeStepSpecification] to [DejsonizeStep].
 *
 * @author Eric Jessé
 */
@StepConverter
internal class DejsonizeStepSpecificationConverter : StepSpecificationConverter<DejsonizeStepSpecification<*, *>> {

    override fun support(stepSpecification: StepSpecification<*, *, *>): Boolean =
        stepSpecification is DejsonizeStepSpecification<*, *>

    override suspend fun <I, O> convert(creationContext: StepCreationContext<DejsonizeStepSpecification<*, *>>) {
        val spec = creationContext.stepSpecification
        val reader = createJsonMapper(spec.mapperConfiguration).readerFor(spec.targetClass.java)
        creationContext.createdStep(DejsonizeStep<I, O>(spec.name, reader))
    }
}

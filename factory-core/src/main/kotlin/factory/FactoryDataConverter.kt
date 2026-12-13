package factory

import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import io.temporal.client.WorkflowClientOptions
import io.temporal.common.converter.DataConverter
import io.temporal.common.converter.DefaultDataConverter
import io.temporal.common.converter.JacksonJsonPayloadConverter

/**
 * Temporal's default Jackson mapper does not register the Kotlin module, so Kotlin data classes
 * (SpecRef, Sandbox, CheckReport, WorkResult) cannot be deserialized: they have no default constructor.
 * Every WorkflowClient — worker, starter, and test environment — must use this converter.
 */
object FactoryDataConverter {
    val instance: DataConverter = DefaultDataConverter.newDefaultInstance()
        .withPayloadConverterOverrides(
            JacksonJsonPayloadConverter(JacksonJsonPayloadConverter.newDefaultObjectMapper().registerKotlinModule()),
        )

    fun clientOptions(): WorkflowClientOptions =
        WorkflowClientOptions.newBuilder().setDataConverter(instance).build()
}

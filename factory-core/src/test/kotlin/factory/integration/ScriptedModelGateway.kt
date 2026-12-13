package factory.integration

import factory.gateway.ModelGateway

/** A model that replays canned responses in order (repeating the last one) and records every prompt. */
class ScriptedModelGateway(private val responses: List<String>) : ModelGateway {
    val prompts = mutableListOf<String>()

    override fun complete(system: String, user: String, onTick: () -> Unit): String {
        prompts += user
        return responses[minOf(prompts.size - 1, responses.size - 1)]
    }
}

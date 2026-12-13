package factory.gateway

import com.fasterxml.jackson.databind.ObjectMapper
import factory.config.nonBlank
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Anything that can turn a prompt into text. The builder only depends on this. */
fun interface ModelGateway {
    /** [onTick] is called periodically while waiting so the caller can heartbeat. */
    fun complete(system: String, user: String, onTick: () -> Unit): String
}

class ModelGatewayException(message: String) : RuntimeException(message)

/**
 * Anthropic Messages API client. Point [baseUrl] at an internal model gateway to route through it.
 */
class AnthropicModelGateway(
    private val apiKey: String,
    private val model: String = DEFAULT_MODEL,
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val maxTokens: Int = 16_000,
    private val requestTimeout: Duration = Duration.ofMinutes(8),
    private val http: HttpClient = HttpClient.newHttpClient(),
) : ModelGateway {

    private val mapper = ObjectMapper()

    override fun complete(system: String, user: String, onTick: () -> Unit): String {
        val body = mapper.writeValueAsString(
            mapOf(
                "model" to model,
                "max_tokens" to maxTokens,
                "system" to system,
                "messages" to listOf(mapOf("role" to "user", "content" to user)),
            ),
        )
        val request = HttpRequest.newBuilder(URI.create(baseUrl.trimEnd('/') + "/v1/messages"))
            .timeout(requestTimeout)
            .header("content-type", "application/json")
            .header("x-api-key", apiKey)
            .header("anthropic-version", "2023-06-01")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build()

        // Async + polling so the activity can heartbeat during a long generation.
        val future = http.sendAsync(request, HttpResponse.BodyHandlers.ofString())
        val response = try {
            var r: HttpResponse<String>? = null
            while (r == null) {
                try {
                    r = future.get(TICK_SECONDS, TimeUnit.SECONDS)
                } catch (_: TimeoutException) {
                    onTick()
                }
            }
            r
        } catch (e: java.util.concurrent.ExecutionException) {
            throw ModelGatewayException("model request failed: ${e.cause?.message ?: e.message}")
        } catch (e: InterruptedException) {
            future.cancel(true)
            throw e
        }

        if (response.statusCode() !in 200..299) {
            throw ModelGatewayException("model gateway returned HTTP ${response.statusCode()}: ${response.body().take(500)}")
        }
        val text = mapper.readTree(response.body()).path("content")
            .filter { it.path("type").asText() == "text" }
            .joinToString("") { it.path("text").asText() }
        if (text.isBlank()) throw ModelGatewayException("model returned no text content")
        return text
    }

    companion object {
        const val DEFAULT_MODEL = "claude-sonnet-5-5"
        const val DEFAULT_BASE_URL = "https://api.anthropic.com"
        private const val TICK_SECONDS = 10L

        /**
         * Reads ANTHROPIC_API_KEY (required), ANTHROPIC_BASE_URL and FACTORY_MODEL (optional)
         * on first use, so a worker can start — and tests can run — without a key configured.
         */
        fun fromEnv(env: Map<String, String> = System.getenv()): ModelGateway = ModelGateway { system, user, onTick ->
            val key = env.nonBlank("ANTHROPIC_API_KEY")
                ?: throw ModelGatewayException("ANTHROPIC_API_KEY is not set on the builder worker")
            AnthropicModelGateway(
                apiKey = key,
                model = env.nonBlank("FACTORY_MODEL") ?: DEFAULT_MODEL,
                baseUrl = env.nonBlank("ANTHROPIC_BASE_URL") ?: DEFAULT_BASE_URL,
            ).complete(system, user, onTick)
        }
    }
}

package io.github.mithun50.hermes.ui.model

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** OpenRouter's catalogue, ordered for an agent: free + tool-capable first, then other tool-capable. */
object OpenRouterModels {
    class BadKey : Exception("bad key")

    /** Models that can't take images, and the free model to use for vision then (from the last fetch). */
    @Volatile var textOnly: Set<String> = emptySet()
        private set
    @Volatile var freeVisionModel: String? = null
        private set

    /** Extra config so a text-only main model can still read photos (Hermes' auxiliary vision). */
    fun visionConfigFor(model: String): List<Pair<String, String>> {
        val vision = freeVisionModel ?: return emptyList()
        return if (model in textOnly) listOf("auxiliary.vision.provider" to "openrouter", "auxiliary.vision.model" to vision) else emptyList()
    }

    suspend fun fetch(key: String): List<String> = withContext(Dispatchers.IO) {
        // Validate the key first (cheap, authenticated endpoint).
        val check = (URL("https://openrouter.ai/api/v1/key").openConnection() as HttpURLConnection).apply {
            setRequestProperty("Authorization", "Bearer $key")
            connectTimeout = 15_000; readTimeout = 20_000
        }
        val code = check.responseCode
        check.disconnect()
        if (code == 401 || code == 403) throw BadKey()

        val conn = (URL("https://openrouter.ai/api/v1/models").openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 30_000
        }
        val body = conn.inputStream.bufferedReader().use { it.readText() }
        conn.disconnect()
        val data = JSONObject(body).getJSONArray("data")
        data class M(val id: String, val tools: Boolean, val free: Boolean, val ctx: Long, val image: Boolean)
        val all = (0 until data.length()).map { i ->
            val m = data.getJSONObject(i)
            val params = m.optJSONArray("supported_parameters")
            val tools = params != null && (0 until params.length()).any { params.getString(it) == "tools" }
            val inputs = m.optJSONObject("architecture")?.optJSONArray("input_modalities")
            val image = inputs != null && (0 until inputs.length()).any { inputs.getString(it) == "image" }
            M(m.getString("id"), tools, m.getString("id").endsWith(":free"), m.optLong("context_length"), image)
        }
        textOnly = all.filterNot { it.image }.map { it.id }.toSet()
        freeVisionModel = all.filter { it.free && it.image }.maxByOrNull { it.ctx }?.id
        // Hermes needs tool calling; models without it can't use tools at all.
        all.filter { it.tools }
            .sortedWith(compareByDescending<M> { it.free }.thenByDescending { it.ctx })
            .map { it.id }
    }
}

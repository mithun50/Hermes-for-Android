package io.github.mithun50.hermes.ui.model

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** OpenRouter's catalogue, ordered for an agent: free + tool-capable first, then other tool-capable. */
object OpenRouterModels {
    class BadKey : Exception("bad key")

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
        data class M(val id: String, val tools: Boolean, val free: Boolean, val ctx: Long)
        val all = (0 until data.length()).map { i ->
            val m = data.getJSONObject(i)
            val params = m.optJSONArray("supported_parameters")
            val tools = params != null && (0 until params.length()).any { params.getString(it) == "tools" }
            M(m.getString("id"), tools, m.getString("id").endsWith(":free"), m.optLong("context_length"))
        }
        // Hermes needs tool calling; models without it can't use tools at all.
        all.filter { it.tools }
            .sortedWith(compareByDescending<M> { it.free }.thenByDescending { it.ctx })
            .map { it.id }
    }
}

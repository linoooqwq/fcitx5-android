/* SPDX-License-Identifier: GPL-3.0-only */
package org.fcitx.fcitx5.android.input.handwriting

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.util.AtomicFile
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URI
import javax.net.ssl.HttpsURLConnection

internal object OnlineHandwriting {
    const val DEFAULT_ENDPOINT = "https://api.openai.com/v1/chat/completions"
    const val DEFAULT_MODEL = "gpt-4.1-mini"

    data class Config(val endpoint: String, val model: String, val key: String) {
        fun hasCredentials(): Boolean = runCatching {
            val uri = URI(endpoint)
            uri.scheme == "https" && uri.host != null && uri.userInfo == null &&
                uri.fragment == null && key.isNotBlank() &&
                key.all { it in '!'..'~' }
        }.getOrDefault(false)

        fun isValid(): Boolean = hasCredentials() && model.isNotBlank()
    }

    class HttpFailure(val status: Int) : IOException()

    data class Provider(val name: String, val config: Config)

    data class Providers(val entries: List<Provider> = emptyList(), val active: Int = -1)

    private fun configFile(context: Context) = AtomicFile(File(context.noBackupFilesDir, "handwriting-ai.json"))

    @Synchronized
    fun load(context: Context): Config? = loadProviders(context).let { it.entries.getOrNull(it.active)?.config }

    @Synchronized
    fun loadProviders(context: Context): Providers = runCatching {
        decodeProviders(JSONObject(configFile(context).readFully().decodeToString()))
    }.getOrDefault(Providers())

    internal fun decodeProviders(json: JSONObject): Providers {
        fun config(item: JSONObject) = Config(item.getString("endpoint"), item.getString("model"), item.getString("key"))
        val entries = json.optJSONArray("providers")
        if (entries == null) {
            val legacy = config(json)
            return Providers(listOf(Provider(URI(legacy.endpoint).host, legacy)), 0)
        }
        return Providers((0 until entries.length()).map { index ->
            val provider = entries.getJSONObject(index)
            Provider(provider.getString("name"), config(provider))
        }, json.getInt("active"))
    }

    internal fun encodeProviders(providers: Providers): JSONObject {
        val entries = JSONArray()
        for ((name, config) in providers.entries) {
            entries.put(JSONObject().put("name", name).put("endpoint", config.endpoint)
                .put("model", config.model).put("key", config.key))
        }
        return JSONObject().put("providers", entries).put("active", providers.active)
    }

    @Synchronized
    fun saveProviders(context: Context, providers: Providers) {
        require(providers.active == -1 || providers.active in providers.entries.indices)
        require(providers.entries.all { it.name.isNotBlank() && it.config.isValid() })
        val file = configFile(context)
        val output = file.startWrite()
        try {
            output.write(encodeProviders(providers).toString().encodeToByteArray())
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
    }

    fun recognize(
        config: Config,
        strokes: List<List<PointF>>,
        localCandidates: List<String> = emptyList()
    ): List<String> {
        val image = encodeInk(strokes)
        val endpoint = chatEndpoint(config.endpoint)
        val request = recognitionRequest(config.model, endpoint, image, strokes.count { it.isNotEmpty() }, localCandidates)
        val response = request(endpoint, config.key, request.toString().encodeToByteArray())
        val message = response.getJSONArray("choices").getJSONObject(0)
            .getJSONObject("message").optString("content")
        return parseCandidates(message)
    }

    internal fun recognitionRequest(
        model: String,
        endpoint: URI,
        image: String,
        strokeCount: Int,
        localCandidates: List<String>
    ): JSONObject {
        val hints = localCandidates.asSequence().filter(::isSingleHan).distinct().take(6).toList()
        val prompt = buildString {
            append("Identify the single handwritten Chinese character in this image. ")
            append("The writer made $strokeCount pen strokes. Cursive strokes may be joined, omitted or distorted. ")
            append("Use the overall structure and the positions of radicals to distinguish similar characters. ")
            if (hints.isNotEmpty()) {
                append("Tentative offline guesses: ${hints.joinToString("、")}. ")
                append("Check each against the image and include better matches outside this list. ")
            }
            append("Output up to five plausible single Han characters, in likelihood order, one per line. ")
            append("Give no explanation. If none is plausible, output an empty list.")
        }
        val content = JSONArray()
            .put(JSONObject().put("type", "text").put("text", prompt))
            .put(JSONObject().put("type", "image_url").put("image_url",
                JSONObject().put("url", "data:image/png;base64,$image")))
        return JSONObject().put("model", model)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
            .apply {
                if (endpoint.host.equals("api.deepseek.com", ignoreCase = true) && model == "deepseek-flash") {
                    put("thinking", JSONObject().put("type", "disabled"))
                    put("max_tokens", 96)
                }
            }
    }

    fun testConnection(config: Config): Boolean {
        val testStrokes = listOf(
            listOf(PointF(42f, 38f), PointF(210f, 38f)),
            listOf(PointF(62f, 125f), PointF(192f, 125f)),
            listOf(PointF(24f, 218f), PointF(232f, 218f))
        )
        return recognize(config, testStrokes).isNotEmpty()
    }

    fun listModels(config: Config): List<String> =
        parseModels(request(modelsEndpoint(config.endpoint), config.key))

    internal fun modelsEndpoint(endpoint: String): URI = apiEndpoint(endpoint, "/models")

    internal fun chatEndpoint(endpoint: String): URI = apiEndpoint(endpoint, "/chat/completions")

    private fun apiEndpoint(endpoint: String, route: String): URI {
        val uri = URI(endpoint)
        val path = uri.rawPath.trimEnd('/')
        val base = path.removeSuffix("/chat/completions").removeSuffix("/models")
        val query = uri.rawQuery?.let { "?$it" }.orEmpty()
        return URI("https://${uri.rawAuthority}$base$route$query")
    }

    internal fun parseModels(response: JSONObject): List<String> {
        val models = response.getJSONArray("data")
        return (0 until models.length()).mapNotNull { i ->
            val id = models.optJSONObject(i)?.opt("id") as? String
            id?.takeIf { it.isNotBlank() }
        }.distinct().sorted()
    }

    private fun request(uri: URI, key: String, body: ByteArray? = null): JSONObject {
        val connection = uri.toURL().openConnection() as HttpsURLConnection
        try {
            connection.requestMethod = if (body == null) "GET" else "POST"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 8_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("Authorization", "Bearer $key")
            if (body != null) {
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.size)
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body) }
            }
            val status = connection.responseCode
            if (status !in 200..299) throw HttpFailure(status)
            val response = connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val buffer = CharArray(4096)
                buildString {
                    while (true) {
                        val count = reader.read(buffer)
                        if (count < 0) break
                        check(length + count <= 1_048_576)
                        append(buffer, 0, count)
                    }
                }
            }
            return JSONObject(response)
        } finally {
            connection.disconnect()
        }
    }

    private val candidatePrefix = Regex("""^(?:\d+[.)、．）]\s*|[-*•]\s+)""")
    private val candidateSeparator = Regex("""[\s,，、]+""")

    internal fun parseCandidates(text: String): List<String> {
        val payload = text.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        if (payload.startsWith('[')) {
            val array = runCatching { JSONArray(payload) }.getOrNull()
            if (array != null) {
                return (0 until array.length()).asSequence()
                    .mapNotNull { array.opt(it) as? String }
                    .map { it.trim() }.filter(::isSingleHan).distinct().take(5).toList()
            }
        }
        return payload.lineSequence()
            .flatMap { line ->
                val candidates = line.trim().replaceFirst(candidatePrefix, "")
                    .split(candidateSeparator).filter { it.isNotEmpty() }
                if (candidates.all(::isSingleHan)) {
                    candidates.asSequence()
                } else {
                    emptySequence()
                }
            }
            .distinct()
            .take(5)
            .toList()
    }

    private fun isSingleHan(text: String): Boolean =
        text.codePointCount(0, text.length) == 1 && isHan(text.codePointAt(0))

    internal fun isHan(codePoint: Int): Boolean = codePoint == 0x3007 ||
        codePoint in 0x3400..0x4DBF || codePoint in 0x4E00..0x9FFF ||
        codePoint in 0xF900..0xFAFF || codePoint in 0x20000..0x2EE5F ||
        codePoint in 0x2F800..0x2FA1F || codePoint in 0x30000..0x3347F

    private fun encodeInk(strokes: List<List<PointF>>): String {
        val points = strokes.flatten()
        val left = points.minOf { it.x }
        val right = points.maxOf { it.x }
        val top = points.minOf { it.y }
        val bottom = points.maxOf { it.y }
        val imageSize = 512
        val center = imageSize / 2f
        val scale = (imageSize - 96f) / maxOf(right - left, bottom - top, 1f)
        fun x(p: PointF) = (p.x - (left + right) / 2) * scale + center
        fun y(p: PointF) = (p.y - (top + bottom) / 2) * scale + center

        val bitmap = Bitmap.createBitmap(imageSize, imageSize, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                strokeWidth = 10f
                strokeCap = Paint.Cap.ROUND
            }
            for (stroke in strokes) {
                if (stroke.isEmpty()) continue
                val start = stroke.first()
                canvas.drawCircle(x(start), y(start), paint.strokeWidth / 2, paint)
                for (i in 1 until stroke.size) {
                    val a = stroke[i - 1]
                    val b = stroke[i]
                    canvas.drawLine(x(a), y(a), x(b), y(b), paint)
                }
            }
            val bytes = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes)
            return Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
        } finally {
            bitmap.recycle()
        }
    }
}

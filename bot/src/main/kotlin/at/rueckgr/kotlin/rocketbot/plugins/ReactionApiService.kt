package at.rueckgr.kotlin.rocketbot.plugins

import at.rueckgr.reactions.apis.ReactionsApi
import at.rueckgr.reactions.infrastructure.ApiResponse
import at.rueckgr.reactions.infrastructure.Serializer
import at.rueckgr.reactions.infrastructure.Success
import at.rueckgr.reactions.models.TextReactionRequest
import com.squareup.moshi.FromJson
import com.squareup.moshi.JsonEncodingException
import com.squareup.moshi.JsonReader
import okhttp3.OkHttpClient
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit

private const val TIMEOUT_MILLIS = 5_000L
private const val INVALID_REACTIONS = "Expected an array of reaction names"

internal class ReactionApiService(baseUrl: String) {
    private val api = ReactionsApi(baseUrl, client)

    fun text(text: String, username: String): List<String> = request {
        api.getTextReactionsWithHttpInfo(TextReactionRequest(text, username))
    }

    fun image(keyword: String, json: String): List<String> = request {
        // The generated client sends ByteArray verbatim, preserving even JSON null and large numbers.
        api.getImageReactionsWithHttpInfo(keyword, json.encodeToByteArray())
    }

    private fun request(call: () -> ApiResponse<List<String>?>): List<String> {
        try {
            val response = call()
            check(response is Success) { "Reaction endpoint returned HTTP ${response.statusCode}" }
            return checkNotNull(response.data) { INVALID_REACTIONS }
        }
        catch (e: InterruptedIOException) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException(e.message).apply { initCause(e) }
            throw IllegalStateException("timed out after $TIMEOUT_MILLIS ms", e)
        }
        catch (e: JsonEncodingException) {
            throw IllegalStateException("invalid JSON response", e)
        }
        catch (e: EOFException) {
            throw IllegalStateException("invalid JSON response", e)
        }
    }

    private companion object {
        init {
            Serializer.moshiBuilder.add(ReactionNamesAdapter)
        }

        val client = OkHttpClient.Builder()
            .callTimeout(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
            .followRedirects(false)
            .build()
    }
}

// Moshi's default string adapter also accepts numbers.
private object ReactionNamesAdapter {
    @FromJson
    fun fromJson(reader: JsonReader): List<String> {
        val names = reader.readJsonValue()
        if (names !is List<*>) throw IOException(INVALID_REACTIONS)
        return names.map { name ->
            if (name !is String || name.isBlank()) throw IOException(INVALID_REACTIONS)
            name
        }
    }
}

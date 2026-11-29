package at.rueckgr.kotlin.rocketbot.plugins

import at.rueckgr.kotlin.rocketbot.AttachmentDownloadService
import at.rueckgr.kotlin.rocketbot.Bot
import at.rueckgr.kotlin.rocketbot.EventHandler
import at.rueckgr.kotlin.rocketbot.OutgoingMessage
import at.rueckgr.kotlin.rocketbot.util.ConfigurationProvider
import at.rueckgr.kotlin.rocketbot.util.Logging
import at.rueckgr.kotlin.rocketbot.util.PngTextReader
import at.rueckgr.kotlin.rocketbot.util.RestApiClient
import at.rueckgr.kotlin.rocketbot.util.logger
import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import java.util.concurrent.CancellationException
import kotlinx.coroutines.runBlocking

class ImageReactionPlugin : AbstractPlugin(), Logging {
    private val jsonReader = ObjectMapper().reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)

    override fun getCommands(): List<String> = emptyList()

    override fun handle(channel: EventHandler.Channel, user: EventHandler.User, message: EventHandler.Message): List<OutgoingMessage> {
        val endpoint = ConfigurationProvider.getConfiguration().plugins?.imageReaction?.endpoint ?: return emptyList()
        // imageUrl links to the thumbnail. Use titleLink to download the original.
        val attachmentUrls = message.attachments.mapNotNull { it.titleLink }
        if (attachmentUrls.isEmpty()) {
            return emptyList()
        }

        val reactions = mutableSetOf<String>()
        val attachmentDownloadService = AttachmentDownloadService()
        HttpClient(CIO) { followRedirects = false }.use { client ->
            for (attachmentUrl in attachmentUrls) {
                try {
                    attachmentDownloadService.download(attachmentUrl).use { downloaded ->
                        PngTextReader.forEachText(downloaded.path) { keyword, text ->
                            if (isJson(text)) {
                                logger().info("PNG text {}: {}", keyword, text)
                                reactions.addAll(requestReactions(client, endpoint, keyword, text))
                            }
                        }
                    }
                }
                catch (e: CancellationException) {
                    throw e
                }
                catch (e: InterruptedException) {
                    throw e
                }
                catch (e: Exception) {
                    logger().warn("Could not process image attachment", e)
                }
            }
        }
        for (reaction in reactions) {
            RestApiClient(Bot.host).addReaction(message.id, reaction)
        }
        return emptyList()
    }

    private fun requestReactions(client: HttpClient, endpoint: String, keyword: String, json: String): List<String> =
        try {
            runBlocking {
                val response = client.post(endpoint) {
                    url.parameters["keyword"] = keyword
                    contentType(ContentType.Application.Json)
                    setBody(json)
                }
                check(response.status.isSuccess()) { "Reaction endpoint returned HTTP ${response.status.value}" }
                val names = jsonReader.readTree(response.bodyAsText())
                check(names.isArray && names.all { it.isTextual && it.textValue().isNotBlank() }) {
                    "Expected an array of reaction names"
                }
                names.map { it.textValue() }
            }
        }
        catch (e: CancellationException) {
            throw e
        }
        catch (e: InterruptedException) {
            throw e
        }
        catch (e: Exception) {
            logger().warn("Could not get reactions from the configured endpoint", e)
            emptyList()
        }

    private fun isJson(text: String): Boolean =
        try {
            !jsonReader.readTree(text).isMissingNode
        }
        catch (_: JsonProcessingException) {
            false
        }

    override fun getHelp(command: String): List<String> = emptyList()

    override fun getProblems(): List<String> = emptyList()

    override fun runInSeriousMode() = false
}

package at.rueckgr.kotlin.rocketbot.plugins

import at.rueckgr.kotlin.rocketbot.ArchiveMessage
import at.rueckgr.kotlin.rocketbot.ArchiveService
import at.rueckgr.kotlin.rocketbot.AttachmentDownloadService
import at.rueckgr.kotlin.rocketbot.Bot
import at.rueckgr.kotlin.rocketbot.EventHandler
import at.rueckgr.kotlin.rocketbot.OutgoingMessage
import at.rueckgr.kotlin.rocketbot.util.ConfigurationProvider
import at.rueckgr.kotlin.rocketbot.util.Logging
import at.rueckgr.kotlin.rocketbot.util.PngTextReader
import at.rueckgr.kotlin.rocketbot.util.ReactionPluginConfiguration
import at.rueckgr.kotlin.rocketbot.util.RestApiClient
import at.rueckgr.kotlin.rocketbot.util.logger
import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import java.util.concurrent.CancellationException
import kotlinx.coroutines.runBlocking

private const val REACTION_REQUEST_TIMEOUT_MILLIS = 5_000L

class ReactionPlugin : AbstractPlugin(), Logging {
    private val jsonMapper = ObjectMapper()
    private val jsonReader = jsonMapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)

    override fun getCommands(): List<String> = emptyList()

    override fun handle(channel: EventHandler.Channel, user: EventHandler.User, message: EventHandler.Message): List<OutgoingMessage> {
        val configuration = ConfigurationProvider.getConfiguration()
        val reactionConfiguration = configuration.plugins?.reaction ?: return emptyList()
        val textEndpoint = reactionConfiguration.textEndpoint?.takeIf { message.message.isNotBlank() }
        val imageEndpoint = reactionConfiguration.imageEndpoint
        // imageUrl links to the thumbnail. Use titleLink to download the original.
        val attachmentUrls = if (imageEndpoint != null) message.attachments.mapNotNull { it.titleLink } else emptyList()
        if (textEndpoint == null && attachmentUrls.isEmpty()) {
            return emptyList()
        }

        val reactions = mutableSetOf<String>()
        createClient().use { client ->
            if (textEndpoint != null) {
                val json = jsonMapper.writeValueAsString(mapOf("text" to message.message, "username" to user.username))
                reactions.addAll(requestReactions(client, textEndpoint, json))
            }
            if (imageEndpoint == null || attachmentUrls.isEmpty()) {
                return@use
            }
            val attachmentDownloadService = AttachmentDownloadService()
            for (attachmentUrl in attachmentUrls) {
                try {
                    attachmentDownloadService.download(attachmentUrl).use { downloaded ->
                        PngTextReader.forEachText(downloaded.path) { keyword, text ->
                            if (isJson(text)) {
                                logger().info("PNG text {}: {}", keyword, text)
                                reactions.addAll(requestReactions(client, imageEndpoint, text, keyword))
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
        postAndVerifyReactions(
            reactions,
            reactionConfiguration.delayMillis,
            botUsername = checkNotNull(configuration.general?.username),
            messageId = message.id,
            fetchMessage = { ArchiveService().getMessage(message.id) }
        ) { reaction ->
            if (!RestApiClient(Bot.host).addReaction(message.id, reaction)) {
                logger().warn("Could not add reaction {} to message {}", reaction, message.id)
            }
        }
        return emptyList()
    }

    internal fun postAndVerifyReactions(
        reactions: Set<String>,
        delayMillis: Long,
        botUsername: String,
        fetchMessage: () -> ArchiveMessage?,
        sleep: (Long) -> Unit = Thread::sleep,
        messageId: String? = null,
        addReaction: (String) -> Unit,
    ) {
        if (reactions.isEmpty()) {
            return
        }

        val desiredReactions = reactions.distinctBy { it.replace(":", "") }.toSet()
        logger().info("Initial reactions to set for message {}: {}", messageId, desiredReactions)
        postReactions(desiredReactions, delayMillis, sleep, addReaction)

        val archivedMessage = fetchMessage() ?: return
        logger().info("Archive reactions for message {}: {}", archivedMessage.id, archivedMessage.reactions)

        val missingReactions = desiredReactions.filterNot { reaction ->
            val archiveKey = ":${reaction.replace(":", "")}:"
            botUsername in archivedMessage.reactions[archiveKey].orEmpty()
        }.toSet()
        if (missingReactions.isNotEmpty()) {
            logger().info("Reactions to retry for message {}: {}", archivedMessage.id, missingReactions)
            postReactions(missingReactions, delayMillis, sleep, addReaction)
        }
    }

    internal fun postReactions(
        reactions: Set<String>,
        delayMillis: Long,
        sleep: (Long) -> Unit = Thread::sleep,
        addReaction: (String) -> Unit,
    ) {
        for (reaction in reactions) {
            if (delayMillis > 0) {
                sleep(delayMillis)
            }
            addReaction(reaction)
        }
    }

    private fun requestReactions(client: HttpClient, endpoint: String, json: String, keyword: String? = null): List<String> =
        try {
            fetchReactions(client, endpoint, json, keyword)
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

    private fun createClient() = HttpClient(CIO) {
        followRedirects = false
        install(HttpTimeout) {
            requestTimeoutMillis = REACTION_REQUEST_TIMEOUT_MILLIS
        }
    }

    private fun fetchReactions(client: HttpClient, endpoint: String, json: String, keyword: String?): List<String> =
        try {
            runBlocking {
                val response = client.post(endpoint) {
                    if (keyword != null) {
                        url.parameters["keyword"] = keyword
                    }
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
        catch (e: HttpRequestTimeoutException) {
            throw IllegalStateException("timed out after $REACTION_REQUEST_TIMEOUT_MILLIS ms", e)
        }

    private fun isJson(text: String): Boolean =
        try {
            !jsonReader.readTree(text).isMissingNode
        }
        catch (_: JsonProcessingException) {
            false
        }

    override fun getHelp(command: String): List<String> = emptyList()

    override fun getProblems(): List<String> =
        getProblems(ConfigurationProvider.getConfiguration().plugins?.reaction)

    internal fun getProblems(configuration: ReactionPluginConfiguration?): List<String> {
        configuration ?: return emptyList()
        val textEndpoint = configuration.textEndpoint
        val imageEndpoint = configuration.imageEndpoint
        if (textEndpoint == null && imageEndpoint == null) {
            return emptyList()
        }

        return createClient().use { client ->
            buildList {
                if (textEndpoint != null) {
                    checkEndpoint(client, "textEndpoint", textEndpoint, """{"text":"Health check","username":"health-check"}""")
                        ?.let { add(it) }
                }
                if (imageEndpoint != null) {
                    checkEndpoint(client, "imageEndpoint", imageEndpoint, """{"healthCheck":true}""", keyword = "health-check")
                        ?.let { add(it) }
                }
            }
        }
    }

    private fun checkEndpoint(
        client: HttpClient,
        endpointName: String,
        endpoint: String,
        json: String,
        keyword: String? = null,
    ): String? =
        try {
            fetchReactions(client, endpoint, json, keyword)
            null
        }
        catch (e: CancellationException) {
            throw e
        }
        catch (e: InterruptedException) {
            throw e
        }
        catch (_: JsonProcessingException) {
            "$endpointName: invalid JSON response"
        }
        catch (e: Exception) {
            "$endpointName: ${e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName}"
        }

    override fun handleBotMessages() = true

    override fun runInSeriousMode() = false
}

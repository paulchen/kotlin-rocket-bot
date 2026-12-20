package at.rueckgr.kotlin.rocketbot.plugins

import at.rueckgr.rocketchat.archive.models.MessageResponse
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
import java.util.concurrent.CancellationException

class ReactionPlugin : AbstractPlugin(), Logging {
    private val jsonReader = ObjectMapper().reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)

    override fun getCommands(): List<String> = emptyList()

    override fun handle(channel: EventHandler.Channel, user: EventHandler.User, message: EventHandler.Message): List<OutgoingMessage> {
        val configuration = ConfigurationProvider.getConfiguration()
        val reactionConfiguration = configuration.plugins?.reaction ?: return emptyList()
        val api = ReactionApiService(reactionConfiguration.reactionsEndpoint ?: return emptyList())
        // imageUrl links to the thumbnail. Use titleLink to download the original.
        val attachmentUrls = message.attachments.mapNotNull { it.titleLink }
        if (message.message.isBlank() && attachmentUrls.isEmpty()) return emptyList()

        val reactions = mutableSetOf<String>()
        if (message.message.isNotBlank()) {
            reactions.addAll(requestReactions { api.text(message.message, user.username) })
        }
        val attachmentDownloadService = AttachmentDownloadService()
        for (attachmentUrl in attachmentUrls) {
            try {
                attachmentDownloadService.download(attachmentUrl).use { downloaded ->
                    PngTextReader.forEachText(downloaded.path) { keyword, text ->
                        if (isJson(text)) {
                            logger().info("PNG text {}: {}", keyword, text)
                            reactions.addAll(requestReactions { api.image(keyword, text) })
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
        fetchMessage: () -> MessageResponse?,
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

    private fun requestReactions(request: () -> List<String>): List<String> =
        try {
            request()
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

    override fun getProblems(): List<String> =
        getProblems(ConfigurationProvider.getConfiguration().plugins?.reaction)

    internal fun getProblems(configuration: ReactionPluginConfiguration?): List<String> {
        val api = ReactionApiService(configuration?.reactionsEndpoint ?: return emptyList())
        return listOfNotNull(
            checkEndpoint("textEndpoint") { api.text("Health check", "health-check") },
            checkEndpoint("imageEndpoint") { api.image("health-check", """{"healthCheck":true}""") }
        )
    }

    private fun checkEndpoint(endpointName: String, request: () -> List<String>): String? =
        try {
            request()
            null
        }
        catch (e: CancellationException) {
            throw e
        }
        catch (e: InterruptedException) {
            throw e
        }
        catch (e: Exception) {
            "$endpointName: ${e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName}"
        }

    override fun handleBotMessages() = true

    override fun runInSeriousMode() = false
}

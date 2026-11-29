package at.rueckgr.kotlin.rocketbot.plugins

import at.rueckgr.kotlin.rocketbot.AttachmentDownloadService
import at.rueckgr.kotlin.rocketbot.Bot
import at.rueckgr.kotlin.rocketbot.EventHandler
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodedPath
import org.apache.logging.log4j.Level
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.core.LogEvent
import org.apache.logging.log4j.core.Logger
import org.apache.logging.log4j.core.appender.AbstractAppender
import org.apache.logging.log4j.core.config.Property
import org.junit.jupiter.api.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageTypeSpecifier
import javax.imageio.metadata.IIOMetadataNode
import javax.imageio.stream.MemoryCacheImageOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ImageReactionPluginTest {
    @Test
    fun `posts each valid JSON block and adds each returned reaction once despite failures`() {
        val png = pngWithText()
        val requests = mutableListOf<String>()
        val engineFactory: () -> HttpClientEngine = {
            MockEngine { request ->
                val path = request.url.encodedPath
                requests += path
                when (path) {
                    "/missing" -> respond("not found", HttpStatusCode.NotFound)
                    "/image" -> respond(png)
                    "/later" -> respond(byteArrayOf(0))
                    else -> error("Unexpected request: $path")
                }
            }
        }
        // The library exposes the engine factory constructor to its own tests.
        val service = AttachmentDownloadService::class.java
            .getConstructor(Function0::class.java)
            .newInstance(engineFactory)
        val reactions = mutableListOf<Pair<String, String>>()
        val endpoint = "https://reactions.example.org/image"
        val postedBodies = mutableListOf<String>()
        val plugin = ImageReactionPlugin(service, { endpoint }, {
            HttpClient(MockEngine) {
                engine {
                    addHandler { request ->
                        assertEquals(endpoint, request.url.toString())
                        assertEquals(HttpMethod.Post, request.method)
                        assertTrue(request.body.contentType!!.match(ContentType.Application.Json))
                        val body = request.body.toByteArray().decodeToString()
                        postedBodies += body
                        when (body) {
                            """{"another":true}""" -> respond("""["sob","sob","eyes"]""")
                            "null" -> respond("unavailable", HttpStatusCode.ServiceUnavailable)
                            """{"ride_id":24621}""" -> respond("""["eyes","sparkles"]""")
                            else -> error("Unexpected POST body: $body")
                        }
                    }
                }
            }
        }) { messageId, emoji ->
            assertEquals(3, postedBodies.size, "Reactions must be applied after all POST requests")
            reactions += messageId to emoji
        }
        val logEvents = mutableListOf<LogEvent>()
        val appender = object : AbstractAppender("image-reaction-test", null, null, true, Property.EMPTY_ARRAY) {
            override fun append(event: LogEvent) {
                logEvents += event.toImmutable()
            }
        }
        val logger = LogManager.getLogger(ImageReactionPlugin::class.java) as Logger
        val originalLevel = logger.level
        val originalHost = Bot.host
        val originalUserId = Bot.userId
        val originalAuthToken = Bot.authToken

        appender.start()
        logger.addAppender(appender)
        try {
            logger.level = Level.INFO
            Bot.host = "chat.example.org"
            Bot.userId = "test-user"
            Bot.authToken = "test-token"
            val attachments = listOf(
                mapOf("title_link" to "/missing"),
                mapOf("audio_url" to "/ignored"),
                mapOf("title_link" to "/image"),
                mapOf("title_link" to "/later")
            ).map { EventHandler.MessageAttachment(it) }

            val replies = plugin.handle(
                EventHandler.Channel("room", "room", EventHandler.ChannelType.CHANNEL),
                EventHandler.User("user", "user"),
                EventHandler.Message("message-id", "", false, attachments)
            )

            assertTrue(replies.isEmpty())
            assertEquals(listOf("""{"another":true}""", "null", """{"ride_id":24621}"""), postedBodies)
            assertEquals(listOf("sob", "eyes", "sparkles").map { "message-id" to it }, reactions)
            assertEquals(listOf("/missing", "/image", "/later"), requests)
            assertEquals(
                listOf("Attachment download failed (HTTP 404)", "Reaction endpoint returned HTTP 503"),
                logEvents.filter { it.level == Level.WARN }.map { it.thrown?.message }
            )
            assertEquals(
                setOf(
                    """PNG text Comment: {"another":true}""",
                    "PNG text Comment: null",
                    """PNG text bimride: {"ride_id":24621}"""
                ),
                logEvents.filter { it.level == Level.INFO }.map { it.message.formattedMessage }.toSet()
            )
        }
        finally {
            Bot.host = originalHost
            Bot.userId = originalUserId
            Bot.authToken = originalAuthToken
            logger.level = originalLevel
            logger.removeAppender(appender)
            appender.stop()
        }
    }

    private fun pngWithText(): ByteArray {
        val image = BufferedImage(1, 1, BufferedImage.TYPE_BYTE_GRAY)
        val writer = ImageIO.getImageWritersByFormatName("png").next()
        val bytes = ByteArrayOutputStream()
        try {
            MemoryCacheImageOutputStream(bytes).use { output ->
                writer.output = output
                val metadata = writer.getDefaultImageMetadata(ImageTypeSpecifier(image), writer.defaultWriteParam)
                val format = metadata.nativeMetadataFormatName
                val root = IIOMetadataNode(format)
                val plain = IIOMetadataNode("tEXt")
                for ((key, value) in listOf("Comment" to """{"another":true}""", "Comment" to "null", "Ignored" to "{} []")) {
                    plain.appendChild(IIOMetadataNode("tEXtEntry").apply {
                        setAttribute("keyword", key)
                        setAttribute("value", value)
                    })
                }
                root.appendChild(plain)
                root.appendChild(IIOMetadataNode("iTXt").apply {
                    appendChild(IIOMetadataNode("iTXtEntry").apply {
                        setAttribute("keyword", "bimride")
                        setAttribute("compressionFlag", "TRUE")
                        setAttribute("compressionMethod", "0")
                        setAttribute("languageTag", "")
                        setAttribute("translatedKeyword", "")
                        setAttribute("text", """{"ride_id":24621}""")
                    })
                })
                metadata.mergeTree(format, root)
                writer.write(null, IIOImage(image, null, metadata), writer.defaultWriteParam)
            }
        }
        finally {
            writer.dispose()
        }
        return bytes.toByteArray()
    }
}

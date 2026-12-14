package at.rueckgr.kotlin.rocketbot

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

class ArchiveServiceTest {
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `returns the complete message from the archive`(hasReactions: Boolean) {
        val reactions = if (hasReactions) """{":rage:":["bot","other"]}""" else "{}"
        MockWebServer().use { server ->
            server.enqueue(jsonResponse("""
                {
                    "id": "message/id",
                    "channelId": "GENERAL",
                    "message": "",
                    "timestamp": "2026-12-14T14:43:01.008Z",
                    "user": {"id": "author-id", "username": "author", "name": null},
                    "reactions": $reactions,
                    "extra": true
                }
            """.trimIndent()))
            val service = ArchiveService(server.url("/").toString().trimEnd('/'))

            assertThat(service.getMessage("message/id")).isEqualTo(
                ArchiveMessage(
                    id = "message/id",
                    channelId = "GENERAL",
                    message = "",
                    timestamp = ZonedDateTime.parse("2026-12-14T14:43:01.008Z"),
                    user = ArchiveMessageUser("author-id", "author", null),
                    reactions = if (hasReactions) mapOf(":rage:" to listOf("bot", "other")) else emptyMap()
                )
            )
            val request = checkNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            assertThat(request.method).isEqualTo("GET")
            assertThat(request.path).isEqualTo("/message/message%2Fid")
        }
    }

    @ParameterizedTest
    @ValueSource(ints = [404, 503])
    fun `returns null when the archive rejects the lookup`(status: Int) {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(status))
            val service = ArchiveService(server.url("/").toString().trimEnd('/'))

            assertThat(service.getMessage("message-id")).isNull()
        }
    }

    @Test
    fun `returns null when the message cannot be decoded`() {
        MockWebServer().use { server ->
            server.enqueue(jsonResponse("""{"reactions":{}}"""))
            val service = ArchiveService(server.url("/").toString().trimEnd('/'))

            assertThat(service.getMessage("message-id")).isNull()
        }
    }

    private fun jsonResponse(body: String) = MockResponse()
        .setHeader("Content-Type", "application/json")
        .setBody(body)
}

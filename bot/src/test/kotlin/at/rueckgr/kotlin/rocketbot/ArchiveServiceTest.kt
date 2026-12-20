package at.rueckgr.kotlin.rocketbot

import at.rueckgr.rocketchat.archive.models.MessageAuthor
import at.rueckgr.rocketchat.archive.models.MessageResponse
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.OffsetDateTime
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
                MessageResponse(
                    id = "message/id",
                    channelId = "GENERAL",
                    message = "",
                    timestamp = OffsetDateTime.parse("2026-12-14T14:43:01.008Z"),
                    user = MessageAuthor("author-id", "author", null),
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

    @Test
    fun `looks up a username as a single path segment and reads its latest message`() {
        MockWebServer().use { server ->
            server.enqueue(jsonResponse("""
                {"user":{"id":"u","username":"a b/c","rooms":["GENERAL"],"mostRecentMessage":{
                    "id":"m","rid":"GENERAL","rawMessage":"hi","message":"hi","timestamp":"2026-12-14T15:43:01+01:00",
                    "username":"a b/c","attachments":[],"editedAt":null,"editedBy":null
                }}}
            """.trimIndent()))
            val user = checkNotNull(ArchiveService(server.url("/").toString()).getUserByUsername("a b/c")).user
            assertThat(user.rooms).containsExactly("GENERAL")
            assertThat(user.mostRecentMessage?.timestamp).isEqualTo(OffsetDateTime.parse("2026-12-14T15:43:01+01:00"))
            assertThat(server.takeRequest().path).isEqualTo("/user/a%20b%2Fc")
        }
    }

    @Test
    fun `reports archive versions and falls back when the archive is unavailable`() {
        MockWebServer().use { server ->
            val service = ArchiveService(server.url("/").toString())
            server.enqueue(jsonResponse("""{"version":{"revision":"abc","commitMessage":"update"},"mongoDbVersion":"8"}"""))
            val version = service.getVersion()
            assertThat(version.version.revision).isEqualTo("abc")
            assertThat(version.version.commitMessage).isEqualTo("update")
            assertThat(version.mongoDbVersion).isEqualTo("8")
            assertThat(server.takeRequest().path).isEqualTo("/version")

            server.enqueue(MockResponse().setResponseCode(503))
            val fallback = service.getVersion()
            assertThat(listOf(fallback.version.revision, fallback.version.commitMessage, fallback.mongoDbVersion))
                .containsOnly("unknown")
        }
    }

    @Test
    fun `user and channel lookups return null for malformed archive responses`() {
        MockWebServer().use { server ->
            val service = ArchiveService(server.url("/").toString())
            repeat(3) { server.enqueue(jsonResponse("{")) }

            assertThat(service.getUserByUsername("alice")).isNull()
            assertThat(service.getUserById("u")).isNull()
            assertThat(service.getChannelInfo("GENERAL")).isNull()
        }
    }

    @Test
    fun `propagates a thread interruption during the version lookup`() {
        MockWebServer().use { server ->
            server.enqueue(jsonResponse("""{"version":{"revision":"abc","commitMessage":"update"},"mongoDbVersion":"8"}"""))
            val service = ArchiveService(server.url("/").toString())

            try {
                assertThrows<InterruptedException> {
                    Thread.currentThread().interrupt()
                    service.getVersion()
                }
            }
            finally {
                Thread.interrupted()
            }
        }
    }

    @Test
    fun `falls back when the archive version arrives after the call timeout`() {
        MockWebServer().use { server ->
            val response = jsonResponse("""{"version":{"revision":"abc","commitMessage":"update"},"mongoDbVersion":"8"}""")
            server.enqueue(response.setBodyDelay(7, TimeUnit.SECONDS))
            val service = ArchiveService(server.url("/").toString())

            assertThat(service.getVersion().version.revision).isEqualTo("unknown")
            assertThat(server.takeRequest().path).isEqualTo("/version")
        }
    }

    @Test
    fun `returns null when the message lookup times out`() {
        MockWebServer().use { server ->
            server.enqueue(jsonResponse("{}").setHeadersDelay(10, TimeUnit.SECONDS))
            val service = ArchiveService(server.url("/").toString())
            org.junit.jupiter.api.Assertions.assertTimeout(java.time.Duration.ofSeconds(8)) {
                assertThat(service.getMessage("slow")).isNull()
            }
        }
    }

    private fun jsonResponse(body: String) = MockResponse()
        .setHeader("Content-Type", "application/json")
        .setBody(body)
}

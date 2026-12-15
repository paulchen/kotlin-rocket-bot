package at.rueckgr.kotlin.rocketbot

import at.rueckgr.kotlin.rocketbot.EventHandler.ChannelType
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class RoomAndUserDirectoryTest {
    @Test
    fun `uses subscriptions first and falls back to the archive only for names`() {
        MockWebServer().use { server ->
            server.enqueue(jsonResponse("""{"id":"archived","name":"old-room","lastActivity":null}"""))
            server.enqueue(jsonResponse("""{"user":{"id":"user-id","username":"alice","mostRecentMessage":null,"rooms":[]}}"""))
            val subscriptions = SubscriptionService()
            subscriptions.handleSubscription("known", "general", ChannelType.CHANNEL, 0)
            val directory = BotRoomAndUserDirectory(subscriptions, ArchiveService(server.url("/").toString().trimEnd('/')))

            assertEquals("general", directory.getChannelName("known"))
            assertEquals(ChannelType.CHANNEL, directory.getRoomType("known"))
            assertNull(directory.getRoomType("archived"))
            assertEquals(0, server.requestCount)

            assertEquals("old-room", directory.getChannelName("archived"))
            assertEquals("alice", directory.getUsername("user-id"))
            assertEquals("/channel/archived", server.takeRequest().path)
            assertEquals("/user/id/user-id", server.takeRequest().path)
        }
    }

    @Test
    fun `reads fresh participant counts for unnamed DMs and tolerates missing counts`() {
        MockWebServer().use { server ->
            val directory = BotRoomAndUserDirectory(SubscriptionService(), ArchiveService(server.url("/").toString().trimEnd('/')))
            for (count in listOf(2, 3, null)) {
                val countField = count?.let { ""","usersCount":$it""" }.orEmpty()
                server.enqueue(jsonResponse("""{"id":"dm","name":null,"lastActivity":null$countField}"""))
                assertEquals(count, directory.getRoomUserCount("dm"))
                assertEquals("/channel/dm", server.takeRequest().path)
            }
            server.enqueue(MockResponse().setResponseCode(503))
            assertNull(directory.getRoomUserCount("dm"))
        }
    }

    @Test
    fun `missing or unreadable archive entries yield an unknown name`() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(jsonResponse("{}"))
            val directory = BotRoomAndUserDirectory(SubscriptionService(), ArchiveService(server.url("/").toString().trimEnd('/')))

            assertNull(directory.getChannelName("missing"))
            assertNull(directory.getUsername("unreadable"))
        }
    }

    private fun jsonResponse(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
}

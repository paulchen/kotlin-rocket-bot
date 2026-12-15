package at.rueckgr.kotlin.rocketbot

import at.rueckgr.kotlin.rocketbot.util.Logging
import at.rueckgr.kotlin.rocketbot.util.VersionInfo
import at.rueckgr.kotlin.rocketbot.util.logger
import at.rueckgr.kotlin.rocketbot.util.time.KZonedDateTimeSerializer
import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.client.engine.cio.*
import io.ktor.client.plugins.*
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.client.request.*
import io.ktor.http.encodeURLPathPart
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URLEncoder
import java.time.ZonedDateTime
import java.util.concurrent.CancellationException

@Serializable
data class UserDetails(val user: User)

@Serializable
data class User(
    val id: String,
    val username: String,
    val mostRecentMessage: Message?,
    val rooms: List<String>
)

@Serializable
data class Message(
    val id: String,
    val rid: String,
    val message: String,
    @Serializable(KZonedDateTimeSerializer::class)
    val timestamp: ZonedDateTime,
    val username: String,
    val attachments: List<Attachment>,
    @Serializable(KZonedDateTimeSerializer::class)
    val editedAt: ZonedDateTime?,
    val editedBy: String?
)

@Serializable
data class Attachment(
    val type: String?,
    val title: String?,
    val titleLink: String?,
    val description: String?,
    val messageLink: String?
)

@Serializable
data class VersionDetails(val version: VersionInfo, val mongoDbVersion: String)

@Serializable
data class ChannelInfo(
    val id: String,
    val name: String? = null,
    @Serializable(KZonedDateTimeSerializer::class)
    val lastActivity: ZonedDateTime? = null,
    val usersCount: Int? = null
)

@Serializable
data class ArchiveMessage(
    val id: String,
    val channelId: String,
    val message: String,
    @Serializable(KZonedDateTimeSerializer::class)
    val timestamp: ZonedDateTime,
    val user: ArchiveMessageUser,
    val reactions: Map<String, List<String>>
)

@Serializable
data class ArchiveMessageUser(val id: String, val username: String, val name: String?)

class ArchiveService(private val baseUrl: String = "http://backend:8081") : Logging {
    fun getMessage(messageId: String): ArchiveMessage? = runBlocking {
        try {
            getClient(requestTimeoutMillis = 5_000L).use { client ->
                val response = client.get("$baseUrl/message/${messageId.encodeURLPathPart()}")
                if (response.status.isSuccess()) {
                    response.body<ArchiveMessage>()
                }
                else {
                    logger().warn("Could not retrieve archive message {}: HTTP {}", messageId, response.status.value)
                    null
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
            logger().warn("Could not retrieve archive message {}", messageId, e)
            null
        }
    }

    fun getUserByUsername(username: String): UserDetails? {
        val encodedUsername = URLEncoder.encode(username, "utf-8")
        return getUserDetails("$baseUrl/user/$encodedUsername")
    }

    fun getUserById(userId: String): UserDetails? {
        val encodedUserId = URLEncoder.encode(userId, "utf-8")
        return getUserDetails("$baseUrl/user/id/$encodedUserId")
    }

    private fun getUserDetails(url: String): UserDetails? {
        return runBlocking {
            try {
                val response = getClient().use { it.get(url) }
                if (response.status.value > 299) {
                    logger().info("Status code received from archive backend: {}", response.status.value)
                    null
                }
                else {
                    response.body<UserDetails>()
                }
            }
            catch (e: ClientRequestException) {
                logger().error("Exception occurred", e)
                null
            }
        }
    }

    private fun getClient(requestTimeoutMillis: Long? = null) = HttpClient(CIO) {
        if (requestTimeoutMillis != null) {
            install(HttpTimeout) {
                this.requestTimeoutMillis = requestTimeoutMillis
            }
        }
        install(ContentNegotiation) {
            json(
                Json {
                    ignoreUnknownKeys = true
                }
            )
        }
    }

    fun getVersion(): VersionDetails {
        return runBlocking {
            try {
                getClient().use { it.get("$baseUrl/version").body() }
            }
            catch (e: Exception) {
                logger().error("Exception occurred", e)
                VersionDetails(VersionInfo("unknown", "unknown"), "unknown")
            }
        }
    }

    fun getChannelInfo(channelId: String): ChannelInfo? {
        val encodedId = URLEncoder.encode(channelId, "utf-8")
        return runBlocking {
            try {
                val response = getClient().use { it.get("$baseUrl/channel/$encodedId") }
                if (response.status.value > 299) {
                    logger().info("Status code received from archive backend: {}", response.status.value)
                    null
                }
                else {
                    response.body<ChannelInfo>()
                }
            }
            catch (e: ClientRequestException) {
                logger().error("Exception occurred", e)
                null
            }
        }
    }
}

package at.rueckgr.kotlin.rocketbot

import at.rueckgr.kotlin.rocketbot.util.Logging
import at.rueckgr.kotlin.rocketbot.util.logger
import at.rueckgr.rocketchat.archive.apis.BotApi
import at.rueckgr.rocketchat.archive.infrastructure.ApiResponse
import at.rueckgr.rocketchat.archive.infrastructure.Success
import at.rueckgr.rocketchat.archive.models.ChannelResponse
import at.rueckgr.rocketchat.archive.models.MessageResponse
import at.rueckgr.rocketchat.archive.models.UserResponse
import at.rueckgr.rocketchat.archive.models.VersionInfo
import at.rueckgr.rocketchat.archive.models.VersionResponse
import okhttp3.OkHttpClient
import java.io.InterruptedIOException
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit

class ArchiveService(baseUrl: String = "http://backend:8081") : Logging {
    private val api = BotApi(baseUrl, client)

    fun getMessage(messageId: String): MessageResponse? =
        request("message $messageId") { api.getMessageWithHttpInfo(messageId) }

    fun getUserByUsername(username: String): UserResponse? =
        request("user by username $username") { api.getUserByUsernameWithHttpInfo(username) }

    fun getUserById(userId: String): UserResponse? =
        request("user by ID $userId") { api.getUserByIdWithHttpInfo(userId) }

    fun getChannelInfo(channelId: String): ChannelResponse? =
        request("channel $channelId") { api.getChannelWithHttpInfo(channelId) }

    fun getVersion(): VersionResponse =
        request("version") { api.getVersionWithHttpInfo() }
            ?: VersionResponse(VersionInfo("unknown", "unknown"), "unknown")

    private inline fun <T> request(resource: String, call: () -> ApiResponse<T?>): T? =
        try {
            val response = call()
            if (response is Success) {
                response.data
            }
            else {
                logger().info("Could not retrieve archive {}: HTTP {}", resource, response.statusCode)
                null
            }
        }
        catch (e: CancellationException) {
            throw e
        }
        catch (e: InterruptedException) {
            throw e
        }
        catch (e: Exception) {
            if (e is InterruptedIOException && Thread.currentThread().isInterrupted) {
                throw InterruptedException(e.message).apply { initCause(e) }
            }
            logger().warn("Could not retrieve archive {}", resource, e)
            null
        }

    private companion object {
        val client = OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build()
    }
}

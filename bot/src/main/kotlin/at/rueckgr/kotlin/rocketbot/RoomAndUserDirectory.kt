package at.rueckgr.kotlin.rocketbot

import at.rueckgr.kotlin.rocketbot.util.Logging
import at.rueckgr.kotlin.rocketbot.util.logger
import java.util.concurrent.CancellationException

internal interface RoomAndUserDirectory {
    fun getRoomType(roomId: String): EventHandler.ChannelType?
    fun getRoomUserCount(roomId: String): Int?
    fun getChannelName(roomId: String): String?
    fun getUsername(userId: String): String?
}

internal class BotRoomAndUserDirectory(
    private val subscriptions: SubscriptionService = Bot.subscriptionService,
    private val archive: ArchiveService = ArchiveService()
) : RoomAndUserDirectory, Logging {
    override fun getRoomType(roomId: String) = subscriptions.getRoomType(roomId)

    override fun getRoomUserCount(roomId: String) = archiveLookup(roomId) { archive.getChannelInfo(roomId)?.usersCount }

    override fun getChannelName(roomId: String) = subscriptions.getChannelNameById(roomId)?.takeIf(String::isNotBlank)
        ?: archiveLookup(roomId) { archive.getChannelInfo(roomId)?.name?.takeIf(String::isNotBlank) }

    override fun getUsername(userId: String) = archiveLookup(userId) { archive.getUserById(userId)?.user?.username?.takeIf(String::isNotBlank) }

    private inline fun <T> archiveLookup(id: String, lookup: () -> T?): T? =
        try {
            lookup()
        }
        catch (e: CancellationException) {
            throw e
        }
        catch (e: InterruptedException) {
            throw e
        }
        catch (e: Exception) {
            logger().warn("Archive lookup failed for ID {}", id, e)
            null
        }
}

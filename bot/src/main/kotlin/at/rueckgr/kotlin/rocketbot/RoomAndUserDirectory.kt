package at.rueckgr.kotlin.rocketbot

internal interface RoomAndUserDirectory {
    fun getRoomType(roomId: String): EventHandler.ChannelType?
    fun getRoomUserCount(roomId: String): Int?
    fun getChannelName(roomId: String): String?
    fun getUsername(userId: String): String?
}

internal class BotRoomAndUserDirectory(
    private val subscriptions: SubscriptionService = Bot.subscriptionService,
    private val archive: ArchiveService = ArchiveService()
) : RoomAndUserDirectory {
    override fun getRoomType(roomId: String) = subscriptions.getRoomType(roomId)

    override fun getRoomUserCount(roomId: String) = archive.getChannelInfo(roomId)?.usersCount

    override fun getChannelName(roomId: String) = subscriptions.getChannelNameById(roomId)?.takeIf(String::isNotBlank)
        ?: archive.getChannelInfo(roomId)?.name?.takeIf(String::isNotBlank)

    override fun getUsername(userId: String) = archive.getUserById(userId)?.user?.username?.takeIf(String::isNotBlank)
}

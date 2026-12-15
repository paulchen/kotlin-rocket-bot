package at.rueckgr.kotlin.rocketbot.plugins

import at.rueckgr.kotlin.rocketbot.EventHandler.Channel
import at.rueckgr.kotlin.rocketbot.EventHandler.ChannelType
import at.rueckgr.kotlin.rocketbot.EventHandler.Message
import at.rueckgr.kotlin.rocketbot.EventHandler.User
import at.rueckgr.kotlin.rocketbot.RoomAndUserDirectory
import at.rueckgr.kotlin.rocketbot.database.Reminder
import at.rueckgr.kotlin.rocketbot.database.reminders
import at.rueckgr.kotlin.rocketbot.reminder.ReminderService
import at.rueckgr.kotlin.rocketbot.util.time.TimeUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.ktorm.database.Database
import org.ktorm.entity.add
import org.ktorm.support.postgresql.PostgreSqlDialect
import java.time.LocalDateTime
import java.util.UUID

class RemindPluginListTest {
    private val paul = User("paul-id", "paul")
    private val alice = User("alice-id", "alice")
    private val general = Channel("general-id", "general", ChannelType.CHANNEL)
    private val privateChannel = Channel("private-id", "private", ChannelType.OTHER)
    private val dm = Channel("paul-dm", null, ChannelType.DIRECT)
    private val nextNotification = LocalDateTime.of(2026, 12, 16, 9, 0)

    private class TestDirectory(
        rooms: List<Channel> = emptyList(),
        users: List<User> = emptyList(),
        private val dmUserCount: Int? = 2
    ) : RoomAndUserDirectory {
        private val roomsById = rooms.associateBy { it.id }
        private val usersById = users.associateBy { it.id }
        val channelLookups = mutableListOf<String>()
        val userLookups = mutableListOf<String>()

        override fun getRoomType(roomId: String) = roomsById[roomId]?.type
        override fun getRoomUserCount(roomId: String): Int? {
            assertEquals("paul-dm", roomId)
            return dmUserCount
        }
        override fun getChannelName(roomId: String): String? {
            channelLookups.add(roomId)
            return roomsById[roomId]?.name
        }
        override fun getUsername(userId: String): String? {
            userLookups.add(userId)
            return usersById[userId]?.username
        }
    }

    @Test
    fun `filters and sorts all four views and keeps foreign DMs and unknown rooms private`() {
        val database = createDatabase()
        listOf(
            reminder(42, alice, general.id, "Review dependencies", interval = 2L, unit = TimeUnit.WEEK),
            reminder(23, paul, dm.id, "Dentist appointment"),
            reminder(17, paul, general.id, "Daily standup", interval = 1L, unit = TimeUnit.DAY),
            reminder(19, alice, privateChannel.id, "Drink water", nextNotification.minusDays(1)),
            reminder(20, paul, privateChannel.id, "Read notes", nextNotification.minusDays(1)),
            reminder(13, alice, dm.id, "Foreign reminder in the calling DM"),
            reminder(12, alice, "alice-dm", "Foreign reminder in a different DM"),
            reminder(11, alice, "unknown-id", "Foreign reminder of unknown type"),
            reminder(10, paul, "unknown-id", "Own reminder of unknown type", nextNotification.minusDays(1))
        ).forEach { database.reminders.add(it) }
        val service = ReminderService()
        val directory = TestDirectory(
            listOf(general, privateChannel, Channel("alice-dm", null, ChannelType.DIRECT)),
            listOf(alice)
        )
        val plugin = RemindPlugin(
            loadReminders = { room, user -> service.getReminders(room, user, database) },
            directory = directory,
            isAdmin = { it == paul }
        )

        assertEquals(
            """
                *Your reminders in this channel:*
                - *Reminder 17*: next notification at *2026-12-16 09:00:00* about Daily standup; repeats every day
            """.trimIndent(),
            reply(plugin, general, "!reminders  \t ")
        )
        assertEquals(emptyList<String>(), directory.channelLookups)
        assertEquals(emptyList<String>(), directory.userLookups)
        assertEquals(
            """
                *Your reminders in all channels:*
                - *Reminder 10*: Channel unknown-id; next notification at *2026-12-15 09:00:00* about Own reminder of unknown type
                - *Reminder 20*: Channel #private; next notification at *2026-12-15 09:00:00* about Read notes
                - *Reminder 17*: Channel #general; next notification at *2026-12-16 09:00:00* about Daily standup; repeats every day
                - *Reminder 23*: DM; next notification at *2026-12-16 09:00:00* about Dentist appointment
            """.trimIndent(),
            reply(plugin, dm, "!reminders")
        )
        assertEquals(emptyList<String>(), directory.userLookups)
        assertEquals(
            """
                *All reminders in this channel:*
                - *Reminder 17*: user paul; next notification at *2026-12-16 09:00:00* about Daily standup; repeats every day
                - *Reminder 42*: user alice; next notification at *2026-12-16 09:00:00* about Review dependencies; repeats every 2 weeks
            """.trimIndent(),
            reply(plugin, general, "!reminders -a")
        )
        directory.channelLookups.clear()
        directory.userLookups.clear()
        assertEquals(
            """
                *All reminders in all channels:*
                - *Reminder 10*: Channel unknown-id; user paul; next notification at *2026-12-15 09:00:00* about Own reminder of unknown type
                - *Reminder 20*: Channel #private; user paul; next notification at *2026-12-15 09:00:00* about Read notes
                - *Reminder 17*: Channel #general; user paul; next notification at *2026-12-16 09:00:00* about Daily standup; repeats every day
                - *Reminder 23*: DM; user paul; next notification at *2026-12-16 09:00:00* about Dentist appointment
                - *Reminder 42*: Channel #general; user alice; next notification at *2026-12-16 09:00:00* about Review dependencies; repeats every 2 weeks
            """.trimIndent(),
            reply(plugin, dm, "!reminders  \t-a \t")
        )
        assertEquals(listOf("unknown-id", privateChannel.id, general.id), directory.channelLookups)
        assertEquals(listOf(alice.id), directory.userLookups)
        assertEquals(
            """
                *All reminders in this channel:*
                - *Reminder 19*: user alice; next notification at *2026-12-15 09:00:00* about Drink water
                - *Reminder 20*: user paul; next notification at *2026-12-15 09:00:00* about Read notes
            """.trimIndent(),
            reply(plugin, privateChannel, "!reminders -a")
        )
    }

    @Test
    fun `group DMs and DMs with unknown size query only the current room even for admins`() {
        for (count in listOf(3, null)) {
            val queries = mutableListOf<Pair<String?, String?>>()
            val plugin = RemindPlugin(
                loadReminders = { room, user -> queries.add(room to user); emptyList() },
                directory = TestDirectory(dmUserCount = count),
                isAdmin = { true }
            )
            assertEquals("You have no reminders in this channel.", reply(plugin, dm, "!reminders"))
            assertEquals("No one has any reminders in this channel.", reply(plugin, dm, "!reminders -a"))
            assertEquals(listOf(dm.id to paul.id, dm.id to null), queries)
        }
    }

    @Test
    fun `rejects invalid arguments and non admins before loading reminders`() {
        val plugin = RemindPlugin(loadReminders = { _, _ -> error("Unexpected database lookup") }, isAdmin = { it == paul })
        assertEquals("Sorry, you are not allowed to do that.", reply(plugin, general, "!reminders -a", alice))
        listOf("-x", "-a -a", "-a extra").forEach { arguments ->
            assertEquals("Invalid input. Usage: `!reminders [-a]`", reply(plugin, dm, "!reminders $arguments"))
            assertEquals("Invalid input. Usage: `!reminders`", reply(plugin, dm, "!reminders $arguments", alice))
        }
        assertEquals("Invalid format of input", reply(plugin, general, "!remind"))
        assertEquals("Invalid input", reply(plugin, general, "!unremind"))
    }

    @Test
    fun `responds once when no reminders are visible`() {
        val directory = TestDirectory()
        val plugin = RemindPlugin(
            loadReminders = { roomId, notifyeeId ->
                if (roomId == null && notifyeeId == null) listOf(reminder(1, alice, "unknown-id", "Hidden")) else emptyList()
            },
            directory = directory,
            isAdmin = { true }
        )
        assertEquals("You have no reminders in this channel.", reply(plugin, general, "!reminders"))
        assertEquals("No one has any reminders in this channel.", reply(plugin, general, "!reminders -a"))
        assertEquals("You have no reminders in any channel or direct message.", reply(plugin, dm, "!reminders"))
        assertEquals(
            "No reminders found for you in any channel or direct message, or for other users in public channels.",
            reply(plugin, dm, "!reminders -a")
        )
        assertEquals(emptyList<String>(), directory.channelLookups)
        assertEquals(emptyList<String>(), directory.userLookups)
    }

    @Test
    fun `shortens subjects without splitting emoji and falls back when a name lookup fails`() {
        val emoji = "👩‍💻"
        val subject = "*Work*\r\n" + emoji.repeat(80)
        val plugin = RemindPlugin(
            loadReminders = { _, _ -> listOf(
                reminder(1, alice, general.id, subject, interval = 2L),
                reminder(2, alice, general.id, "a".repeat(80)),
                reminder(3, alice, general.id, "b".repeat(81))
            ) },
            directory = TestDirectory(listOf(general.copy(name = null))),
            isAdmin = { true }
        )
        val prefix = "Channel general-id; user alice-id; next notification at *2026-12-16 09:00:00* about "
        assertEquals(
            "*All reminders in all channels:*\n" +
                "- *Reminder 1*: ${prefix}\\*Work\\* ${emoji.repeat(72)}\u2026\n" +
                "- *Reminder 2*: $prefix${"a".repeat(80)}\n" +
                "- *Reminder 3*: $prefix${"b".repeat(79)}\u2026",
            reply(plugin, dm, "!reminders -a")
        )
    }

    private fun reply(plugin: RemindPlugin, channel: Channel, command: String, user: User = paul) =
        plugin.handle(channel, user, Message("message-id", command, false)).single().message

    private fun reminder(
        reminderId: Long,
        recipient: User,
        roomId: String,
        text: String,
        time: LocalDateTime = nextNotification,
        interval: Long? = null,
        unit: TimeUnit? = null
    ) = Reminder {
        id = reminderId
        notifyer = if (recipient == paul) alice.id else paul.id
        notifyee = recipient.id
        channel = roomId
        subject = text
        createdAt = time.minusDays(2)
        nextNotification = time
        notifyInterval = interval
        notifyUnit = unit
    }

    private fun createDatabase() = Database.connect(
        url = "jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1",
        dialect = PostgreSqlDialect()
    ).apply {
        useConnection { connection ->
            connection.createStatement().use { statement ->
                statement.execute("""
                    CREATE TABLE reminder (
                        id BIGINT PRIMARY KEY,
                        notifyer VARCHAR NOT NULL,
                        notifyee VARCHAR NOT NULL,
                        channel VARCHAR NOT NULL,
                        subject VARCHAR NOT NULL,
                        created_at TIMESTAMP NOT NULL,
                        next_notification TIMESTAMP NOT NULL,
                        notify_interval BIGINT,
                        notify_unit VARCHAR
                    )
                """.trimIndent())
            }
        }
    }
}

package at.rueckgr.kotlin.rocketbot.plugins

import at.rueckgr.kotlin.rocketbot.*
import at.rueckgr.kotlin.rocketbot.database.Reminder
import at.rueckgr.kotlin.rocketbot.database.Reminders
import at.rueckgr.kotlin.rocketbot.database.reminders
import at.rueckgr.kotlin.rocketbot.reminder.ReminderService
import at.rueckgr.kotlin.rocketbot.reminder.calculateNextExecution
import at.rueckgr.kotlin.rocketbot.util.ConfigurationProvider
import at.rueckgr.kotlin.rocketbot.util.Db
import at.rueckgr.kotlin.rocketbot.util.Logging
import at.rueckgr.kotlin.rocketbot.util.logger
import at.rueckgr.kotlin.rocketbot.util.time.DateTimeParser
import at.rueckgr.kotlin.rocketbot.util.time.TimeUnit
import org.ktorm.dsl.eq
import org.ktorm.dsl.from
import org.ktorm.dsl.map
import org.ktorm.dsl.select
import org.ktorm.entity.add
import org.ktorm.entity.find
import org.ktorm.entity.removeIf
import java.text.BreakIterator
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.temporal.TemporalAdjusters
import java.util.Locale

data class MessageParts(val targetUsername: String, val subject: String, val timespec: String)

data class Timespec(val nextNotification: LocalDateTime, val notifyInterval: Long?, val notifyUnit: TimeUnit?)

class RemindException(message: String): Exception(message)

class RemindPlugin internal constructor(
    private val loadReminders: (String?, String?) -> List<Reminder> = { channelId, notifyeeId ->
        reminderService.getReminders(channelId, notifyeeId)
    },
    private val directory: RoomAndUserDirectory = BotRoomAndUserDirectory(),
    private val isAdmin: (EventHandler.User) -> Boolean = {
        ConfigurationProvider.getConfiguration().plugins?.admin?.admins?.contains(it.id) ?: false
    }
) : AbstractPlugin(), Logging {
    companion object {
        private val reminderService = ReminderService()
        private val notificationFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        private val lineBreaks = Regex("""\R""")
        private val markdownCharacters = Regex("""[\\`*_\[\]<>~|]""")
        private const val SUBJECT_LENGTH = 80
        private const val ELLIPSIS = "\u2026"
    }

    override fun getCommands(): List<String> = listOf("remind", "unremind", "reminders")

    override fun init() {
        reminderService.scheduleExecution()
    }

    override fun handle(channel: EventHandler.Channel, user: EventHandler.User, message: EventHandler.Message) =
        try {
            when (message.message.substringBefore(' ')) {
                "!remind" -> addReminder(channel, user, message)
                "!unremind" -> removeReminder(user, message)
                "!reminders" -> listReminders(channel, user, message.message.substringAfter(' ', ""))
                else -> emptyList()
            }
        }
        catch (e: RemindException) {
            listOf(OutgoingMessage(e.message ?: "Unknown problem occurred"))
        }

    private fun addReminder(channel: EventHandler.Channel, user: EventHandler.User, message: EventHandler.Message): List<OutgoingMessage> {
        val (targetUsername, subject, timespecString) = splitRemindMessage(message)
        val notifyeeId = if (targetUsername == "me") {
            user.id
        }
        else {
            val notifyee: UserDetails = ArchiveService().getUserByUsername(targetUsername)
                ?: throw RemindException("Unknown user $targetUsername")
            if (!notifyee.user.rooms.contains(channel.id)) {
                throw RemindException("User $targetUsername is not in this room")
            }
            notifyee.user.id
        }
        if (notifyeeId != user.id && !isAdmin(user)) {
            throw RemindException("Sorry, you are not allowed to do that.")
        }
        if (notifyeeId == Bot.userId) {
            throw RemindException("Sorry, I won't remind myself about anything.")
        }
        val timespec = parseTimespec(timespecString, LocalDateTime.now())
            ?: throw RemindException("Invalid time/interval specification")

        val id = createReminder(channel.id, user.id, notifyeeId, subject, timespec)
        reminderService.scheduleExecution()
        return listOf(OutgoingMessage("@${user.username} Will do! Use `!unremind $id` to cancel."))
    }

    private fun listReminders(
        channel: EventHandler.Channel,
        user: EventHandler.User,
        arguments: String
    ): List<OutgoingMessage> {
        val showAll = when (arguments.trim()) {
            "" -> false
            "-a" -> true
            else -> {
                val usage = if (isAdmin(user)) "!reminders [-a]" else "!reminders"
                throw RemindException("Invalid input. Usage: `$usage`")
            }
        }
        if (showAll && !isAdmin(user)) {
            throw RemindException("Sorry, you are not allowed to do that.")
        }

        val acrossChannels = channel.type == EventHandler.ChannelType.DIRECT &&
            (directory.getRoomUserCount(channel.id) ?: -1) in 0..2
        val reminders = loadReminders(channel.id.takeUnless { acrossChannels }, user.id.takeUnless { showAll })
        val roomTypes = if (acrossChannels) {
            reminders.map { it.channel }.distinct().associateWith { roomId ->
                if (roomId == channel.id) channel.type else directory.getRoomType(roomId)
            }
        }
        else {
            emptyMap()
        }
        val visible = if (acrossChannels && showAll) {
            reminders.filter {
                it.notifyee == user.id || roomTypes[it.channel] == EventHandler.ChannelType.CHANNEL
            }
        }
        else {
            reminders
        }
        if (visible.isEmpty()) {
            val message = when {
                acrossChannels && showAll -> "No reminders found for you in any channel or direct message, or for other users in public channels."
                acrossChannels -> "You have no reminders in any channel or direct message."
                showAll -> "No one has any reminders in this channel."
                else -> "You have no reminders in this channel."
            }
            return listOf(OutgoingMessage(message))
        }

        val channelLabels = if (acrossChannels) {
            visible.map { it.channel }.distinct().associateWith { roomId ->
                if (roomTypes[roomId] == EventHandler.ChannelType.DIRECT) {
                    "DM"
                }
                else {
                    directory.getChannelName(roomId)?.let { "Channel #${inlineText(it)}" }
                        ?: "Channel ${inlineText(roomId)}"
                }
            }
        }
        else {
            emptyMap()
        }
        val usernames = if (showAll) {
            visible.map { it.notifyee }.distinct().associateWith { userId ->
                if (userId == user.id) user.username else directory.getUsername(userId) ?: userId
            }
        }
        else {
            emptyMap()
        }
        val owner = if (showAll) "All" else "Your"
        val scope = if (acrossChannels) "all channels" else "this channel"
        val response = visible.joinToString(separator = "\n", prefix = "*$owner reminders in $scope:*\n") {
            formatReminder(it, channelLabels[it.channel], usernames[it.notifyee])
        }
        return listOf(OutgoingMessage(response))
    }

    private fun formatReminder(reminder: Reminder, channelLabel: String?, username: String?): String = buildString {
        append("- *Reminder ${reminder.id}*: ")
        if (channelLabel != null) {
            append("$channelLabel; ")
        }
        if (username != null) {
            append("user ${inlineText(username)}; ")
        }
        val timestamp = reminder.nextNotification.format(notificationFormat)
        append("next notification at *$timestamp* about ${inlineText(shortenSubject(reminder.subject))}")
        val interval = reminder.notifyInterval
        val unit = reminder.notifyUnit
        if (interval != null && unit != null) {
            if (interval == 1L) {
                append("; repeats every ${unit.singular}")
            }
            else {
                append("; repeats every $interval ${unit.plural}")
            }
        }
    }

    private fun shortenSubject(subject: String): String {
        val line = subject.replace(lineBreaks, " ").trim()
        // Cut at grapheme boundaries to keep emoji and combining marks intact.
        val characters = BreakIterator.getCharacterInstance(Locale.ROOT)
        characters.setText(line)
        val cutAt = characters.next(SUBJECT_LENGTH - ELLIPSIS.length)
        if (cutAt == BreakIterator.DONE) {
            return line
        }
        val firstOverLimit = characters.next(ELLIPSIS.length + 1)
        return if (firstOverLimit == BreakIterator.DONE) line else line.substring(0, cutAt) + ELLIPSIS
    }

    private fun inlineText(value: String) = value.replace(lineBreaks, " ")
        .replace(markdownCharacters) { "\\${it.value}" }
        .replace("@", "@\uFEFF")

    private fun createReminder(channelId: String, notifyerId: String, notifyeeId: String, reminderSubject: String, timespec: Timespec): Long {
        val reminder = Reminder {
            notifyer = notifyerId
            notifyee = notifyeeId
            channel = channelId
            subject = reminderSubject
            createdAt = LocalDateTime.now()
            nextNotification = timespec.nextNotification
            notifyInterval = timespec.notifyInterval
            notifyUnit = timespec.notifyUnit
        }
        logger().info("Creating reminder {}", reminder)
        Db().connection.reminders.add(reminder)
        return reminder.id!!
    }

    fun splitRemindMessage(message: EventHandler.Message): MessageParts {
        // !remind <user> about <subject> (at|in|every|daily at|weekly on <weekday> at)
        val aboutPos = message.message.indexOf(" about ", 8)
        var timespecPos = listOf(" at ", " in ", " every ")
            .maxOfOrNull { message.message.lastIndexOf(it) }!!
        // Keep "daily at" together instead of including "daily" in the subject.
        val dailyPos = message.message.lastIndexOf(" daily at ")
        if (dailyPos >= 0 && timespecPos == dailyPos + " daily".length) {
            timespecPos = dailyPos
        }
        // Keep "weekly on <weekday> at" together as well.
        val weeklyPos = message.message.lastIndexOf(" weekly on ")
        if (weeklyPos >= 0 && timespecPos == message.message.indexOf(" at ", weeklyPos)) {
            timespecPos = weeklyPos
        }
        if (aboutPos < 9 || timespecPos == -1) {
            throw RemindException("Invalid format of input")
        }

        val username = message.message.substring(8, aboutPos).trim()
        val subject = message.message.substring(aboutPos + 7, timespecPos).trim()
        val timespec = message.message.substring(timespecPos + 1).trim()
        if (username.isBlank() || subject.isBlank() || timespec.isBlank()) {
            throw RemindException("Invalid format of input")
        }

        return MessageParts(username, subject, timespec)
    }

    fun parseTimespec(timespecString: String, referenceTime: LocalDateTime): Timespec? =
        if (timespecString.startsWith("at")) {
            parseAtTimespec(timespecString.substring(3), referenceTime)
        }
        else if (timespecString.startsWith("in")) {
            parseInTimespec(timespecString.substring(3), referenceTime)
        }
        else if (timespecString.startsWith("daily at ")) {
            parseDailyTimespec(timespecString.substring(9), referenceTime)
        }
        else if (timespecString.startsWith("weekly on ")) {
            parseWeeklyTimespec(timespecString.substring(10), referenceTime)
        }
        else if (timespecString.startsWith("every")) {
            parseEveryTimespec(timespecString.substring(6), referenceTime)
        }
        else {
            null
        }

    private fun parseAtTimespec(timespecString: String, referenceTime: LocalDateTime): Timespec? {
        try {
            val date = DateTimeParser().parse(timespecString, referenceTime) ?: return null
            return Timespec(date, null, null)
        }
        catch (_: DateTimeParseException) {
            return null
        }
    }

    private fun parseDailyTimespec(timespecString: String, referenceTime: LocalDateTime): Timespec? {
        if (!"""[0-9]{1,2}:[0-9]{2}(:[0-9]{2})?""".toRegex().matches(timespecString)) {
            return null
        }
        val parsed = parseAtTimespec(timespecString, referenceTime) ?: return null
        return Timespec(parsed.nextNotification, 1L, TimeUnit.DAY)
    }

    private fun parseWeeklyTimespec(timespecString: String, referenceTime: LocalDateTime): Timespec? {
        val match = """([a-zA-Z]+) at ([0-9]{1,2}:[0-9]{2}(:[0-9]{2})?)""".toRegex()
            .matchEntire(timespecString) ?: return null
        val weekdayString = match.groupValues[1]
        val timeString = match.groupValues[2]
        val weekday = DayOfWeek.entries.find {
            it.name.equals(weekdayString, ignoreCase = true) ||
                it.name.take(3).equals(weekdayString, ignoreCase = true)
        } ?: return null

        // Start with the most recent weekday so overflow can still fire this week:
        // on Wednesday at 02:00, Tuesday 28:00 means Wednesday at 04:00.
        val date = referenceTime.toLocalDate().with(TemporalAdjusters.previousOrSame(weekday))
        val parsed = parseAtTimespec("$date $timeString", referenceTime) ?: return null
        val nextNotification = if (parsed.nextNotification.isBefore(referenceTime)) {
            parsed.nextNotification.plusWeeks(1)
        }
        else {
            parsed.nextNotification
        }
        return Timespec(nextNotification, 1L, TimeUnit.WEEK)
    }

    private fun parseInTimespec(timespecString: String, referenceTime: LocalDateTime): Timespec? {
        val timespec = parseEveryTimespec(timespecString, referenceTime) ?: return null
        return Timespec(timespec.nextNotification, null, null)
    }

    private fun parseEveryTimespec(timespecString: String, referenceTime: LocalDateTime): Timespec? {
        val regex = """([0-9]+)\s*([a-z]+)""".toRegex(RegexOption.IGNORE_CASE)
        val matchResult = regex.matchEntire(timespecString) ?: return null
        val (countString, unitString) = matchResult.destructured
        val count = countString.toLong()
        if (count == 0L) {
            return null
        }
        val unit = parseUnit(unitString) ?: return null
        val nextExecution = calculateNextExecution(count, unit, referenceTime, referenceTime)

        return Timespec(nextExecution, count, unit)
    }

    private fun parseUnit(unitString: String) =
        TimeUnit.entries
            .find { it.singular == unitString || it.plural == unitString || it.abbreviation == unitString }

    private fun removeReminder(user: EventHandler.User, message: EventHandler.Message): List<OutgoingMessage> {
        val parts = message.message.split(" ")
        if (parts.size != 2 || parts[1].toLongOrNull() == null) {
            throw RemindException("Invalid input")
        }
        val reminderId = parts[1].toLong()
        val reminder = Db().connection.reminders.find { it.id eq reminderId } ?: throw RemindException("Unknown reminder id")
        if (!isAdmin(user) && reminder.notifyer != user.id && reminder.notifyee != user.id) {
            throw RemindException("Sorry, you are not allowed to do that")
        }
        Db().connection.reminders.removeIf { it.id eq reminderId }
        reminderService.scheduleExecution()
        return listOf(OutgoingMessage("Reminder $reminderId removed"))
    }

    override fun getHelp(command: String) = when(command) {
        "remind" -> listOf(
            "`!remind` adds a reminder. Format: `!remind {<nickname>|me} about <subject> <timespec>`\n" +
            "`<timespec>` can be\n" +
            "- an absolute date/time, e.g. `at 13:37`\n" +
            "- a time period, e.g. `in 42 hours`\n" +
            "- an interval, e.g. `every 30 seconds`\n" +
            "- a daily time, e.g. `daily at 13:37` (formats: `H:mm` or `H:mm:ss`)\n" +
            "- a weekly time, e.g. `weekly on Tue at 13:37` (formats: `H:mm` or `H:mm:ss`; " +
            "English weekday names such as `Tuesday` or three-letter abbreviations such as `Tue`, case-insensitive)\n"
        )
        "unremind" -> listOf("`!unremind` cancels a reminder that was created using `!remind`.")
        "reminders" -> listOf(
            "`!reminders [-a]` lists your reminders in this room. In a direct message confirmed to have at most two " +
                "participants, it lists your reminders across channels.\n" +
                "Admins can use `-a` to include reminders for other users. In the cross-channel list, other users' reminders " +
                "are shown only for public channels."
        )
        else -> emptyList()
    }

    override fun getProblems(): List<String> {
        val problems = mutableListOf<String>()

        val overdueRemindersCount = reminderService.getOverdueReminders().count()
        if (overdueRemindersCount > 0) {
            problems.add("$overdueRemindersCount overdue reminders")
        }

        return problems
    }

    override fun getAdditionalStatus(): Map<String, String> {
        val totalRemindersCount = Db().connection
            .from(Reminders)
            .select()
            .map { Reminders.createEntity(it) }
            .count()
        val overdueRemindersCount = reminderService.getOverdueReminders().count()
        return mapOf(
            "number of reminders" to totalRemindersCount.toString(),
            "overdue reminders" to overdueRemindersCount.toString(),
            "next reminder execution" to (reminderService.getNextSchedulerExecution()?.toString() ?: "not scheduled")
        )
    }
}

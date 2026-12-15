package at.rueckgr.kotlin.rocketbot.reminder

import at.rueckgr.kotlin.rocketbot.Bot
import at.rueckgr.kotlin.rocketbot.BotRoomAndUserDirectory
import at.rueckgr.kotlin.rocketbot.MessageQueueItem
import at.rueckgr.kotlin.rocketbot.RoomAndUserDirectory
import at.rueckgr.kotlin.rocketbot.database.Reminder
import at.rueckgr.kotlin.rocketbot.database.Reminders
import at.rueckgr.kotlin.rocketbot.database.reminders
import at.rueckgr.kotlin.rocketbot.util.Db
import at.rueckgr.kotlin.rocketbot.util.Logging
import at.rueckgr.kotlin.rocketbot.util.handleExceptions
import at.rueckgr.kotlin.rocketbot.util.logger
import org.ktorm.database.Database
import org.ktorm.dsl.*
import org.ktorm.entity.removeIf
import java.time.Duration
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

class ReminderService internal constructor(private val directory: RoomAndUserDirectory = BotRoomAndUserDirectory()) : Logging {
    private val executorService = Executors.newScheduledThreadPool(1)
    private var schedule: ScheduledFuture<*>? = null
    private var nextSchedulerExecution: LocalDateTime? = null

    fun scheduleExecution() {
        val nextReminder = try {
            getNextReminder(Db().connection)
        }
        catch (e: Exception) {
            logger().error(e)
            LocalDateTime.now().plusSeconds(30)
        }
        if (nextReminder == null) {
            nextSchedulerExecution = null
            return
        }
        val seconds = if (nextReminder.isBefore(LocalDateTime.now())) {
            30
        }
        else {
            Duration.between(LocalDateTime.now(), nextReminder).seconds + 1
        }
        logger().info("Scheduling next reminder execution for {} (in {} seconds)", nextReminder, seconds)

        synchronized(this) {
            schedule?.cancel(false)
            schedule = executorService.schedule({ handleExceptions { executeReminder() } }, seconds, TimeUnit.SECONDS)
            nextSchedulerExecution = nextReminder
        }
    }

    private fun executeReminder() {
        logger().info("Checking for due reminders")
        try {
            val database = Db().connection
            val reminders = getDueReminders(database, LocalDateTime.now())
            reminders.forEach {
                if (remind(it)) {
                    updateOrRemove(database, it)
                }
            }
        }
        catch (e: Throwable) {
            logger().error(e.message, e)
        }
        scheduleExecution()
    }

    private fun getDueReminders(database: Database, dateTime: LocalDateTime) = database
            .from(Reminders)
            .select()
            .where { Reminders.nextNotification lte dateTime }
            .map { Reminders.createEntity(it) }

    private fun getNextReminder(database: Database): LocalDateTime? = database
            .from(Reminders)
            .select(Reminders.nextNotification)
            .orderBy(Reminders.nextNotification.asc())
            .limit(1)
            .map { it[Reminders.nextNotification] }
            .firstOrNull()

    fun getOverdueReminders() = getDueReminders(Db().connection, LocalDateTime.now().minusMinutes(10))

    internal fun getReminders(channelId: String?, notifyeeId: String?, database: Database = Db().connection): List<Reminder> =
        database.from(Reminders)
            .select()
            .whereWithConditions { conditions ->
                if (channelId != null) {
                    conditions += Reminders.channel eq channelId
                }
                if (notifyeeId != null) {
                    conditions += Reminders.notifyee eq notifyeeId
                }
            }
            .orderBy(Reminders.nextNotification.asc(), Reminders.id.asc())
            .map { Reminders.createEntity(it) }

    fun getNextSchedulerExecution() = nextSchedulerExecution

    private fun remind(reminder: Reminder): Boolean {
        val notifyer = if(reminder.notifyer == reminder.notifyee) {
            "You"
        }
        else {
            '@' + (directory.getUsername(reminder.notifyer) ?: return false)
        }
        val notifyee = directory.getUsername(reminder.notifyee) ?: return false
        val nextNotification = if(reminder.notifyUnit == null || reminder.notifyInterval == null) {
            ""
        }
        else {
            val next = calculateNextExecution(reminder.notifyInterval!!, reminder.notifyUnit!!, reminder.nextNotification, LocalDateTime.now())
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
            "; next notification after $next, use `!unremind ${reminder.id}` to cancel"
        }
        val message = "@$notifyee $notifyer told me to remind you about ${reminder.subject}${nextNotification}"
        Bot.outgoingMessageQueue.add(MessageQueueItem(reminder.channel, null, message))
        return true
    }

    private fun updateOrRemove(database: Database, reminder: Reminder) {
        if (reminder.notifyUnit != null && reminder.notifyInterval != null) {
            val nextExecution = calculateNextExecution(reminder.notifyInterval!!, reminder.notifyUnit!!, reminder.nextNotification, LocalDateTime.now())
            logger().info("Calculated next execution for reminder ${reminder.id} at $nextExecution")
            reminder.nextNotification = nextExecution
            reminder.flushChanges()
        }
        else {
            database.reminders.removeIf { it.id eq reminder.id!! }
        }
    }
}

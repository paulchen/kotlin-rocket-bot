package at.rueckgr.kotlin.rocketbot.plugins

import at.rueckgr.kotlin.rocketbot.*
import at.rueckgr.kotlin.rocketbot.exception.ConfigurationException
import at.rueckgr.kotlin.rocketbot.util.*
import de.focus_shift.jollyday.core.HolidayManager
import de.focus_shift.jollyday.core.ManagerParameters
import java.time.*
import java.time.temporal.ChronoUnit
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

class TumbleweedPlugin internal constructor(
    private val directory: RoomAndUserDirectory = BotRoomAndUserDirectory()
) : AbstractPlugin(), Logging {
    private val nextExecutions = mutableMapOf<String, LocalDateTime>()
    private val lastActivities = mutableMapOf<String, LocalDateTime>()
    private val scheduledFutures = mutableMapOf<String, ScheduledFuture<*>>()
    private val executorService = Executors.newScheduledThreadPool(1)

    override fun getCommands() = emptyList<String>()

    override fun handle(channel: EventHandler.Channel, user: EventHandler.User, message: EventHandler.Message): List<OutgoingMessage> {
        if (getChannelIds(getConfiguration()?.tumbleweedChannels)?.contains(channel.id) == true) {
            // The bot processes messages asynchronously.
            // To avoid multiple timers to be started, we need to apply synchronization
            // to all code that cancels and/or schedules executions.
            synchronized(this) {
                lastActivities[channel.id] = LocalDateTime.now()
                cancelExecution(channel.id)
                scheduleExecution(channel.id)
            }
        }
        return emptyList()
    }

    override fun handleOwnMessage(channel: EventHandler.Channel, user: EventHandler.User, message: EventHandler.Message): List<OutgoingMessage> = this.handle(channel, user, message)

    private fun cancelExecution(roomId: String) {
        logger().debug("Cancelling execution for room {}", roomId)

        scheduledFutures[roomId]?.cancel(false)
        scheduledFutures.remove(roomId)
    }

    private fun scheduleExecution(roomId: String) {
        val seconds = calculateNextExecution(roomId) ?: return
        if (seconds <= 0) {
            logger().debug("Next execution in channel {} is overdue ({} seconds in the past), immediately posting tumbleweed", roomId, seconds)
            postTumbleweed(roomId)
        }
        else {
            logger().debug("Scheduling next execution in channel {} for {} (in {} seconds)", roomId, nextExecutions[roomId], seconds)

            val scheduledFuture = executorService.schedule({ logExceptions { postTumbleweed(roomId) } }, seconds, TimeUnit.SECONDS)
            scheduledFutures[roomId] = scheduledFuture
        }
    }

    private fun calculateNextExecution(roomId: String): Long? {
        val configuration = try {
            validateConfiguration()
        }
        catch (_: ConfigurationException) {
            return null
        }

        val lastActivity = lastActivities[roomId] ?: return null
        val timeRange = configuration.maximumInactivity!! - configuration.minimumInactivity!!
        val secondsFromLastExecution = (0..timeRange).random() + configuration.minimumInactivity
        logger().debug("Next execution {} seconds after last activity (range: {} to {} seconds)",
            secondsFromLastExecution, configuration.minimumInactivity, configuration.maximumInactivity)
        val nextExecution = if(SeriousModeService().isInSeriousMode(roomId) &&
                lastActivity.plusSeconds(secondsFromLastExecution).isBefore(LocalDateTime.now())) {
            LocalDateTime.now().plusHours(1)
        }
        else {
            lastActivity.plusSeconds(secondsFromLastExecution)
        }

        val actualNextExecution = if (nextExecution.toLocalTime().isAfter(configuration.dayEnd)) {
            val day = nextExecution.toLocalDate().plusDays(1)
            LocalDateTime.of(day, calculcateDayStart(configuration, day))
        }
        else {
            val dayStart = calculcateDayStart(configuration, nextExecution.toLocalDate())
            if (nextExecution.toLocalTime().isBefore(dayStart)) {
                LocalDateTime.of(nextExecution.toLocalDate(), dayStart)
            }
            else {
                nextExecution
            }
        }
        nextExecutions[roomId] = actualNextExecution

        logger().debug("Calculated next execution for channel {} at {}", roomId, actualNextExecution)

        return ChronoUnit.SECONDS.between(LocalDateTime.now(), actualNextExecution)
    }

    private fun calculcateDayStart(configuration: TumbleweedPluginConfiguration, day: LocalDate) =
        if (configuration.dayStartWeekend == null) {
            configuration.dayStart
        }
        else if (day.dayOfWeek == DayOfWeek.SATURDAY || day.dayOfWeek == DayOfWeek.SUNDAY) {
            configuration.dayStartWeekend
        }
        else if (configuration.holidayCountry == null) {
            configuration.dayStart
        }
        else if (isHoliday(configuration.holidayCountry, day)) {
            configuration.dayStartWeekend
        }
        else {
            configuration.dayStart
        }

    private fun isHoliday(countryCode: String, day: LocalDate): Boolean {
        val holiday = HolidayManager.getInstance(ManagerParameters.create(countryCode)).isHoliday(day)
        logger().debug("Is {} a holiday in {}? {}", day, countryCode, holiday)
        return holiday
    }

    private fun postTumbleweed(roomId: String) {
        if (SeriousModeService().isInSeriousMode(roomId)) {
            logger().debug("Not posting tumbleweed as $roomId currently is in serious mode")

            synchronized(this) {
                cancelExecution(roomId)
                scheduleExecution(roomId)
            }

            return
        }

        try {
            val configuration = validateConfiguration()
            if (configuration.tumbleweedUrls!!.isNotEmpty()) {
                val lastIndex = configuration.tumbleweedUrls.size - 1
                val index = (0..lastIndex).random()
                val url = configuration.tumbleweedUrls[index]

                logger().debug("Posting tumbleweed {} to channel {}", url, roomId)

                Bot.outgoingMessageQueue.add(MessageQueueItem(roomId, null, url))

                // the method handleOwnMessage() will be called where the next execution will be scheduled
            }
        }
        catch (_: ConfigurationException) {
            /* don't post tumbleweed */
        }
    }

    override fun getHelp(command: String) = emptyList<String>()

    override fun reinit() {
        init()
    }

    override fun init() {
        synchronized(this) {
            HashMap(scheduledFutures).forEach { cancelExecution(it.key) }
            nextExecutions.clear()
            lastActivities.clear()
        }

        val configuration = try {
            validateConfiguration()
        }
        catch (e: ConfigurationException) {
            logger().info(e)
            return
        }

        synchronized(this) {
            getChannelIds(configuration.tumbleweedChannels)
                ?.forEach {
                    val lastActivity = Bot.subscriptionService.getNewestTimestampSeen(it)
                    val localDateTime = lastActivity?.let { toLocalDateTime(Instant.ofEpochMilli(lastActivity)) }
                    logger().debug("Determined last activity in room {} to be: {}", it, localDateTime)
                    if (localDateTime != null) {
                        lastActivities[it] = localDateTime
                        scheduleExecution(it)
                    }
                }
        }
    }

    private fun getChannelIds(channelNames: List<String>?) = channelNames?.mapNotNull { Bot.subscriptionService.getChannelIdByName(it) }

    private fun getChannelName(channelId: String) = directory.getChannelName(channelId) ?: channelId

    override fun getProblems(): List<String> {
        val problems = mutableListOf<String>()
        try {
            validateConfiguration()
        }
        catch (e: ConfigurationException) {
            problems.add(e.message ?: "Configuration error")
        }

        nextExecutions
            .filter { it.value.isBefore(LocalDateTime.now()) }
            .map { "Next execution for channel ${getChannelName(it.key)} is in the past: ${it.value}" }
            .forEach { problems.add(it) }

        return problems
    }

    override fun handleBotMessages() = true

    private fun validateConfiguration(): TumbleweedPluginConfiguration {
        val configuration = getConfiguration()
        if (configuration?.tumbleweedChannels == null ||
            configuration.tumbleweedUrls.isNullOrEmpty() ||
            configuration.minimumInactivity == null ||
            configuration.maximumInactivity == null ||
            configuration.dayStart == null ||
            configuration.dayEnd == null
        ) {
            throw ConfigurationException(0, "Configuration is incomplete")
        }
        if (configuration.minimumInactivity > configuration.maximumInactivity) {
            throw ConfigurationException(0, "Configuration contains invalid range for inactivity")
        }
        if (configuration.dayStart.isAfter(configuration.dayEnd)) {
            throw ConfigurationException(0, "Configuration contains invalid range for day")
        }
        if (configuration.dayStartWeekend != null && configuration.dayStartWeekend.isAfter(configuration.dayEnd)) {
            throw ConfigurationException(0, "Configuration contains invalid range for weekends")
        }
        return configuration
    }

    private fun getConfiguration() = ConfigurationProvider.getConfiguration().plugins?.tumbleweed

    override fun getAdditionalStatus(): Map<String, String> {
        val (activities, executions) = synchronized(this) { lastActivities.toMap() to nextExecutions.toMap() }
        val names = (activities.keys + executions.keys).associateWith(::getChannelName)
        return buildMap {
            activities.forEach { (id, time) -> put("last activity in room ${names.getValue(id)}", time.toString()) }
            executions.forEach { (id, time) -> put("next execution for room ${names.getValue(id)}", time.toString()) }
        }
    }
}



package at.rueckgr.kotlin.rocketbot.plugins

import at.rueckgr.kotlin.rocketbot.EventHandler
import at.rueckgr.kotlin.rocketbot.util.time.TimeUnit
import spock.lang.Specification

import java.time.LocalDateTime

class RemindPluginTest extends Specification {
    def testSplitRemindMessageSuccess(message, username, subject, timespec) {
        given:
            def messageObject = new EventHandler.Message("test-message", message, false)
            def plugin = new RemindPlugin()

        when:
            def result = plugin.splitRemindMessage(messageObject)

        then:
            result.targetUsername == username
            result.subject == subject
            result.timespec == timespec

        where:
            message                                                                  | username | subject                           | timespec
            "!remind abc about def in 10min"                                         | "abc"    | "def"                             | "in 10min"
            "!remind abc about xyz about qwertz in 10min"                            | "abc"    | "xyz about qwertz"                | "in 10min"
            "!remind abc about def in xyz in 10min"                                  | "abc"    | "def in xyz"                      | "in 10min"
            "!remind about about about in in 10min"                                  | "about"  | "about in"                        | "in 10min"
            "!remind me about lunch daily at 12:00"                                  | "me"     | "lunch"                           | "daily at 12:00"
            "!remind me about lunch daily at 4:00:30"                                | "me"     | "lunch"                           | "daily at 4:00:30"
            "!remind me about work at home in peace every day daily at 9:00"         | "me"     | "work at home in peace every day" | "daily at 9:00"
            "!remind me about daily news at 12:00"                                   | "me"     | "daily news"                      | "at 12:00"
            "!remind me about daily at noon daily at 12:00"                          | "me"     | "daily at noon"                   | "daily at 12:00"
            "!remind abc about lunch at 12:00"                                       | "abc"    | "lunch"                           | "at 12:00"
            "!remind me about breakfast at 4:00:30"                                  | "me"     | "breakfast"                       | "at 4:00:30"
            "!remind abc about meeting at 2026-11-15 13:37"                          | "abc"    | "meeting"                         | "at 2026-11-15 13:37"
            "!remind me about work at home at 18:00"                                 | "me"     | "work at home"                    | "at 18:00"
            "!remind me about check in every day at 9:00"                            | "me"     | "check in every day"              | "at 9:00"
            "!remind abc about stretch every 30 seconds"                             | "abc"    | "stretch"                         | "every 30 seconds"
            "!remind me about break every 25min"                                     | "me"     | "break"                           | "every 25min"
            "!remind abc about backup every 1 day"                                   | "abc"    | "backup"                          | "every 1 day"
            "!remind me about check every room every 2 hours"                        | "me"     | "check every room"                | "every 2 hours"
            "!remind me about work at home in peace every 3 days"                    | "me"     | "work at home in peace"           | "every 3 days"
            "!remind me about lunch weekly on Tuesday at 12:00"                      | "me"     | "lunch"                           | "weekly on Tuesday at 12:00"
            "!remind abc about breakfast weekly on Tue at 4:00:30"                   | "abc"    | "breakfast"                       | "weekly on Tue at 4:00:30"
            "!remind me about work at home in peace every day weekly on tue at 9:00" | "me"     | "work at home in peace every day" | "weekly on tue at 9:00"
            "!remind me about daily at noon weekly on Tue at 28:00"                  | "me"     | "daily at noon"                   | "weekly on Tue at 28:00"
            "!remind me about weekly on Tuesday at noon weekly on Wed at 12:00"      | "me"     | "weekly on Tuesday at noon"       | "weekly on Wed at 12:00"
            "!remind me about weekly on updates every 2 hours"                       | "me"     | "weekly on updates"               | "every 2 hours"
            "!remind me about weekly on Tuesday at noon at 13:00"                    | "me"     | "weekly on Tuesday at noon"       | "at 13:00"
            "!remind me about weekly on updates daily at 12:00"                      | "me"     | "weekly on updates"               | "daily at 12:00"
    }

    def testParseDailyTimespec(time, referenceTime, expected) {
        when:
            def result = new RemindPlugin().parseTimespec("daily at " + time, referenceTime)

        then:
            result.nextNotification == expected
            result.nextNotification == new RemindPlugin().parseTimespec("at " + time, referenceTime).nextNotification
            result.notifyInterval == 1L
            result.notifyUnit == TimeUnit.DAY

        where:
            time       | referenceTime                            | expected
            "18:30"    | LocalDateTime.of(2026, 11, 15, 12, 0)    | LocalDateTime.of(2026, 11, 15, 18, 30)
            "4:00:30"  | LocalDateTime.of(2026, 11, 15, 12, 0)    | LocalDateTime.of(2026, 11, 16, 4, 0, 30)
            "12:00"    | LocalDateTime.of(2026, 11, 15, 12, 0)    | LocalDateTime.of(2026, 11, 15, 12, 0)
            "12:00"    | LocalDateTime.of(2026, 11, 15, 12, 0, 1) | LocalDateTime.of(2026, 11, 16, 12, 0)
            "0:00"     | LocalDateTime.of(2026, 12, 31, 23, 59)   | LocalDateTime.of(2027, 1, 1, 0, 0)
            "28:00"    | LocalDateTime.of(2026, 11, 15, 2, 0)     | LocalDateTime.of(2026, 11, 15, 4, 0)
            "28:00"    | LocalDateTime.of(2026, 11, 15, 17, 0)    | LocalDateTime.of(2026, 11, 16, 4, 0)
            "23:90"    | LocalDateTime.of(2026, 11, 15, 1, 0)     | LocalDateTime.of(2026, 11, 16, 0, 30)
            "23:59:90" | LocalDateTime.of(2026, 11, 15, 1, 0)     | LocalDateTime.of(2026, 11, 16, 0, 0, 30)
    }

    def testReminderHelp() {
        expect:
            new RemindPlugin().getHelp("remind").join("\n").contains("daily at 13:37")
            new RemindPlugin().getHelp("remind").join("\n").contains("H:mm:ss")
            new RemindPlugin().getHelp("remind").join("\n").contains("weekly on Tue at 13:37")
            new RemindPlugin().getHelp("remind").join("\n").contains("Tuesday")
            new RemindPlugin().getHelp("remind").join("\n").contains("case-insensitive")
    }

    def testSplitRemindMessageFailure(message) {
        given:
            def messageObject = new EventHandler.Message("test-message", message, false)
            def plugin = new RemindPlugin()

        when:
            plugin.splitRemindMessage(messageObject)

        then:
            def e = thrown(RemindException)
            e.message == "Invalid format of input"

        where:
            message                    | _
            "wtf"                      | _
            "!remind abc"              | _
            "!remind abc about x"      | _
            "!remind abc in 10min"     | _
            "about x in 10min"         | _
            "!remind about in"         | _
            "!remind x about in"       | _
            "!remind about x in 10min" | _

    }

    def testParseTimespecSuccess(input, referenceTime, nextNotification, notifyInterval, notifyUnit) {
        given:
            def plugin = new RemindPlugin()

        when:
            def timespec = plugin.parseTimespec(input, referenceTime)

        then:
            timespec.nextNotification == nextNotification
            timespec.notifyInterval == notifyInterval
            timespec.notifyUnit == notifyUnit

        where:
            input                          | referenceTime                            | nextNotification                          | notifyInterval | notifyUnit
            "in 10 min"                    | LocalDateTime.of(2023, 12, 10, 17, 22)   | LocalDateTime.of(2023, 12, 10, 17, 32)    | null           | null
            "in 10min"                     | LocalDateTime.of(2023, 12, 10, 17, 22)   | LocalDateTime.of(2023, 12, 10, 17, 32)    | null           | null
            "every 25 min"                 | LocalDateTime.of(2023, 12, 7, 14, 47)    | LocalDateTime.of(2023, 12, 7, 15, 12)     | 25L            | TimeUnit.MINUTE
            "every 25min"                  | LocalDateTime.of(2023, 12, 7, 14, 47)    | LocalDateTime.of(2023, 12, 7, 15, 12)     | 25L            | TimeUnit.MINUTE
            "every 25 minutes"             | LocalDateTime.of(2023, 12, 7, 14, 47)    | LocalDateTime.of(2023, 12, 7, 15, 12)     | 25L            | TimeUnit.MINUTE
            "at 12:26"                     | LocalDateTime.of(2023, 12, 5, 17, 56)    | LocalDateTime.of(2023, 12, 6, 12, 26)     | null           | null
            "weekly on Monday at 12:00"    | LocalDateTime.of(2026, 11, 16, 9, 0)     | LocalDateTime.of(2026, 11, 16, 12, 0)     | 1L             | TimeUnit.WEEK
            "weekly on Mon at 12:00"       | LocalDateTime.of(2026, 11, 16, 9, 0)     | LocalDateTime.of(2026, 11, 16, 12, 0)     | 1L             | TimeUnit.WEEK
            "weekly on Tuesday at 12:00"   | LocalDateTime.of(2026, 11, 16, 9, 0)     | LocalDateTime.of(2026, 11, 17, 12, 0)     | 1L             | TimeUnit.WEEK
            "weekly on Tue at 12:00"       | LocalDateTime.of(2026, 11, 16, 9, 0)     | LocalDateTime.of(2026, 11, 17, 12, 0)     | 1L             | TimeUnit.WEEK
            "weekly on Wednesday at 12:00" | LocalDateTime.of(2026, 11, 16, 9, 0)     | LocalDateTime.of(2026, 11, 18, 12, 0)     | 1L             | TimeUnit.WEEK
            "weekly on Wed at 12:00"       | LocalDateTime.of(2026, 11, 16, 9, 0)     | LocalDateTime.of(2026, 11, 18, 12, 0)     | 1L             | TimeUnit.WEEK
            "weekly on Thursday at 12:00"  | LocalDateTime.of(2026, 11, 16, 9, 0)     | LocalDateTime.of(2026, 11, 19, 12, 0)     | 1L             | TimeUnit.WEEK
            "weekly on Thu at 12:00"       | LocalDateTime.of(2026, 11, 16, 9, 0)     | LocalDateTime.of(2026, 11, 19, 12, 0)     | 1L             | TimeUnit.WEEK
            "weekly on Friday at 12:00"    | LocalDateTime.of(2026, 11, 16, 9, 0)     | LocalDateTime.of(2026, 11, 20, 12, 0)     | 1L             | TimeUnit.WEEK
            "weekly on Fri at 12:00"       | LocalDateTime.of(2026, 11, 16, 9, 0)     | LocalDateTime.of(2026, 11, 20, 12, 0)     | 1L             | TimeUnit.WEEK
            "weekly on Saturday at 12:00"  | LocalDateTime.of(2026, 11, 16, 9, 0)     | LocalDateTime.of(2026, 11, 21, 12, 0)     | 1L             | TimeUnit.WEEK
            "weekly on Sat at 12:00"       | LocalDateTime.of(2026, 11, 16, 9, 0)     | LocalDateTime.of(2026, 11, 21, 12, 0)     | 1L             | TimeUnit.WEEK
            "weekly on Sunday at 12:00"    | LocalDateTime.of(2026, 11, 16, 9, 0)     | LocalDateTime.of(2026, 11, 22, 12, 0)     | 1L             | TimeUnit.WEEK
            "weekly on Sun at 12:00"       | LocalDateTime.of(2026, 11, 16, 9, 0)     | LocalDateTime.of(2026, 11, 22, 12, 0)     | 1L             | TimeUnit.WEEK
            "weekly on tUeSdAy at 4:00:30" | LocalDateTime.of(2026, 11, 16, 9, 0)     | LocalDateTime.of(2026, 11, 17, 4, 0, 30)  | 1L             | TimeUnit.WEEK
            "weekly on tUE at 12:00"       | LocalDateTime.of(2026, 11, 17, 9, 0)     | LocalDateTime.of(2026, 11, 17, 12, 0)     | 1L             | TimeUnit.WEEK
            "weekly on Tue at 12:00"       | LocalDateTime.of(2026, 11, 17, 12, 0)    | LocalDateTime.of(2026, 11, 17, 12, 0)     | 1L             | TimeUnit.WEEK
            "weekly on Tue at 12:00"       | LocalDateTime.of(2026, 11, 17, 12, 0, 1) | LocalDateTime.of(2026, 11, 24, 12, 0)     | 1L             | TimeUnit.WEEK
            "weekly on Mon at 9:00"        | LocalDateTime.of(2026, 11, 22, 12, 0)    | LocalDateTime.of(2026, 11, 23, 9, 0)      | 1L             | TimeUnit.WEEK
            "weekly on Fri at 0:00"        | LocalDateTime.of(2026, 12, 31, 23, 59)   | LocalDateTime.of(2027, 1, 1, 0, 0)        | 1L             | TimeUnit.WEEK
            "weekly on Mon at 0:00"        | LocalDateTime.of(2026, 12, 28, 0, 0, 1)  | LocalDateTime.of(2027, 1, 4, 0, 0)        | 1L             | TimeUnit.WEEK
            "weekly on Tue at 28:00"       | LocalDateTime.of(2026, 11, 17, 2, 0)     | LocalDateTime.of(2026, 11, 18, 4, 0)      | 1L             | TimeUnit.WEEK
            "weekly on Tue at 28:00"       | LocalDateTime.of(2026, 11, 18, 2, 0)     | LocalDateTime.of(2026, 11, 18, 4, 0)      | 1L             | TimeUnit.WEEK
            "weekly on Tue at 28:00"       | LocalDateTime.of(2026, 11, 18, 4, 0)     | LocalDateTime.of(2026, 11, 18, 4, 0)      | 1L             | TimeUnit.WEEK
            "weekly on Tue at 28:00"       | LocalDateTime.of(2026, 11, 18, 4, 0, 1)  | LocalDateTime.of(2026, 11, 25, 4, 0)      | 1L             | TimeUnit.WEEK
            "weekly on Tue at 23:90"       | LocalDateTime.of(2026, 11, 18, 0, 0)     | LocalDateTime.of(2026, 11, 18, 0, 30)     | 1L             | TimeUnit.WEEK
            "weekly on Tue at 23:59:90"    | LocalDateTime.of(2026, 11, 18, 0, 0)     | LocalDateTime.of(2026, 11, 18, 0, 0, 30)  | 1L             | TimeUnit.WEEK
            "weekly on Tue at 99:99:99"    | LocalDateTime.of(2026, 11, 21, 0, 0)     | LocalDateTime.of(2026, 11, 21, 4, 40, 39) | 1L             | TimeUnit.WEEK
            "weekly on Sun at 28:00"       | LocalDateTime.of(2026, 11, 16, 2, 0)     | LocalDateTime.of(2026, 11, 16, 4, 0)      | 1L             | TimeUnit.WEEK
    }

    def testParseTimespecFailure(input) {
        given:
            def plugin = new RemindPlugin()
            def now = LocalDateTime.now()

        when:
            def timespec = plugin.parseTimespec(input, now)

        then:
            timespec == null

        where:
            input                               | _
            "daily at "                         | _
            "daily at noon"                     | _
            "daily at 4:0"                      | _
            "daily at 4:00:0"                   | _
            "daily at 123:00"                   | _
            "daily at 2026-11-15"               | _
            "daily at 2026-11-15 12:00"         | _
            "daily at 15.11. 12:00"             | _
            "daily at 12:00 extra"              | _
            "daily 12:00"                       | _
            "wtf"                               | _
            "in 10 wtf"                         | _
            "in xy"                             | _
            "in 0h"                             | _
            "every 10 foo"                      | _
            "every asdf"                        | _
            "at xy"                             | _
            "at 12345"                          | _
            "at 2023-12"                        | _
            "weekly on Tue"                     | _
            "weekly on Tue at "                 | _
            "weekly on at 12:00"                | _
            "weekly Tue at 12:00"               | _
            "weekly on Funday at 12:00"         | _
            "weekly on Tu at 12:00"             | _
            "weekly on Tues at 12:00"           | _
            "weekly on 2 at 12:00"              | _
            "weekly on Tue at noon"             | _
            "weekly on Tue at 4:0"              | _
            "weekly on Tue at 4:00:0"           | _
            "weekly on Tue at 123:00"           | _
            "weekly on Tue at -1:00"            | _
            "weekly on Tue at 2026-11-17"       | _
            "weekly on Tue at 2026-11-17 12:00" | _
            "weekly on Tue at 17.11. 12:00"     | _
            "weekly on Tue at 12:00 extra"      | _
    }
}

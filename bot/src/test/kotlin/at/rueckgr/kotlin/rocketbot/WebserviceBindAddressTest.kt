package at.rueckgr.kotlin.rocketbot

import at.rueckgr.kotlin.rocketbot.util.UserConfiguration
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.exc.ValueInstantiationException
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class WebserviceBindAddressTest {
    private val mapper = ObjectMapper(YAMLFactory()).findAndRegisterModules()

    private fun read(webservice: String): BotConfiguration {
        val yaml = """
            general:
              host: chat.example.org
              username: bot
              password: test
              ignoredChannels: []
              botId: example
        """.trimIndent() + "\n" + webservice
        return mapper.readValue(yaml, UserConfiguration::class.java).toBotConfiguration()
    }

    @Test
    fun `missing section or address defaults to loopback`() {
        assertEquals("127.0.0.1", read("").webserviceBindAddress)
        assertEquals("127.0.0.1", read("webservice: {users: []}").webserviceBindAddress)
    }

    @Test
    fun `passes explicit IPv4 and IPv6 addresses to the library`() {
        for (address in listOf("0.0.0.0", "192.0.2.1", "::1")) {
            val config = read("webservice: {bindAddress: '$address'}")
            assertEquals(address, config.webserviceBindAddress)
            assertEquals(8082, config.webservicePort)
        }
    }

    @Test
    fun `blank address is rejected during configuration loading`() {
        assertThrows(ValueInstantiationException::class.java) { read("webservice: {bindAddress: ' '}") }
    }
}

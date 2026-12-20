package at.rueckgr.kotlin.rocketbot.plugins

import at.rueckgr.rocketchat.archive.models.MessageResponse
import at.rueckgr.rocketchat.archive.models.MessageAuthor
import at.rueckgr.kotlin.rocketbot.util.ReactionPluginConfiguration
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.exc.ValueInstantiationException
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.OffsetDateTime
import java.util.concurrent.TimeUnit

class ReactionPluginTest {
    private val server = MockWebServer()
    private val plugin = ReactionPlugin()
    private val jsonMapper = ObjectMapper()

    @BeforeEach
    fun startServer() = server.start()

    @AfterEach
    fun stopServer() = server.close()

    @Test
    fun `reads the reaction delay from YAML and defaults to zero when omitted`() {
        val endpoint = server.url("/").toString()
        val configuration = readConfiguration("reactionsEndpoint: $endpoint")
        assertThat(configuration.reactionsEndpoint).isEqualTo(endpoint)
        assertThat(configuration.delayMillis).isZero()
        assertThat(readConfiguration("delayMillis: 500").delayMillis).isEqualTo(500L)
    }

    @Test
    fun `rejects a negative reaction delay in YAML`() {
        assertThatThrownBy { readConfiguration("delayMillis: -1") }
            .isInstanceOf(ValueInstantiationException::class.java)
            .hasMessageContaining("plugins.reaction.delayMillis must be non-negative")
    }

    @Test
    fun `waits before every reaction including the first`() {
        val events = mutableListOf<String>()

        plugin.postReactions(linkedSetOf("thumbsup", "heart"), 500L, { events.add("wait $it") }) {
            events.add("add $it")
        }

        assertThat(events).containsExactly("wait 500", "add thumbsup", "wait 500", "add heart")
    }

    @Test
    fun `posts reactions without waiting when the delay is zero`() {
        val posted = mutableListOf<String>()

        plugin.postReactions(linkedSetOf("thumbsup", "heart"), 0L, { error("Unexpected wait") }) { posted.add(it) }

        assertThat(posted).containsExactly("thumbsup", "heart")
    }

    @Test
    fun `does not wait when there are no reactions to post`() {
        plugin.postReactions(emptySet(), 500L, { error("Unexpected wait") }) { error("Unexpected reaction") }
    }

    @Test
    fun `checks the archive after posting and retries only missing bot reactions with the configured delay`() {
        val events = mutableListOf<String>()
        plugin.postAndVerifyReactions(
            linkedSetOf("thumbsup", ":thumbsup:", ":heart:", "rage"),
            500L,
            botUsername = "bot",
            fetchMessage = {
                events.add("verify")
                archiveMessage(mapOf(":thumbsup:" to listOf("bot"), ":heart:" to listOf("other")))
            },
            sleep = { events.add("wait $it") }
        ) { events.add("add $it") }

        assertThat(events).containsExactly(
            "wait 500", "add thumbsup", "wait 500", "add :heart:", "wait 500", "add rage",
            "verify", "wait 500", "add :heart:", "wait 500", "add rage"
        )
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `retries once only when the archive confirms the reaction is missing`(archiveAvailable: Boolean) {
        val events = mutableListOf<String>()
        plugin.postAndVerifyReactions(
            setOf("thumbsup"), 0L, "bot",
            fetchMessage = {
                events.add("verify")
                if (archiveAvailable) archiveMessage(emptyMap()) else null
            }
        ) { events.add("add $it") }

        val expected = if (archiveAvailable) listOf("add thumbsup", "verify", "add thumbsup")
            else listOf("add thumbsup", "verify")
        assertThat(events).containsExactlyElementsOf(expected)
    }

    @Test
    fun `does not retry reactions already set by the bot`() {
        val posted = mutableListOf<String>()
        plugin.postAndVerifyReactions(
            setOf("thumbsup"), 0L, "bot",
            fetchMessage = { archiveMessage(mapOf(":thumbsup:" to listOf("other", "bot"))) }
        ) { posted.add(it) }

        assertThat(posted).containsExactly("thumbsup")
    }

    @Test
    fun `does not query the archive for an empty batch`() {
        plugin.postAndVerifyReactions(
            emptySet(), 0L, "bot",
            fetchMessage = { error("Unexpected archive lookup") }
        ) { error("Unexpected reaction") }
    }

    private fun archiveMessage(reactions: Map<String, List<String>>) = MessageResponse(
        id = "message-id",
        channelId = "GENERAL",
        message = "hello",
        timestamp = OffsetDateTime.parse("2026-12-14T14:43:01.008Z"),
        user = MessageAuthor("author-id", "author", null),
        reactions = reactions
    )

    @Test
    fun `skips health checks when no endpoints are configured`() {
        assertThat(plugin.getProblems(null)).isEmpty()
        assertThat(plugin.getProblems(ReactionPluginConfiguration())).isEmpty()
        assertThat(server.requestCount).isZero()
    }

    @ParameterizedTest
    @ValueSource(strings = ["null", "\"hello\"", "123456789012345678901", "[false, null]", "{\"n\":1}"])
    fun `preserves the original image JSON and encodes the keyword`(json: String) {
        server.enqueue(MockResponse().setBody("""["smile"]"""))
        val api = ReactionApiService(server.url("/api/").toString())

        assertThat(api.image("a & b", json)).containsExactly("smile")

        val request = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertThat(request.path).isEqualTo("/api/image?keyword=a%20%26%20b")
        assertThat(request.body.readUtf8()).isEqualTo(json)
    }

    @ParameterizedTest
    @ValueSource(strings = ["[123]", "[null]", "[\"  \"]"])
    fun `rejects invalid reaction names`(response: String) {
        server.enqueue(MockResponse().setBody(response))
        assertThatThrownBy { ReactionApiService(server.url("/").toString()).text("hello", "alice") }
            .hasMessage("Expected an array of reaction names")
    }

    @Test
    fun `posts the health check payloads and accepts valid reaction lists`() {
        server.enqueue(MockResponse().setBody("[]"))
        server.enqueue(MockResponse().setBody("""["thumbsup"]"""))

        assertThat(plugin.getProblems(bothEndpoints())).isEmpty()

        assertPost("/text", """{"text":"Health check","username":"health-check"}""")
        assertPost("/image?keyword=health-check", """{"healthCheck":true}""")
        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test
    fun `reports one problem when only the image endpoint returns malformed JSON`() {
        server.enqueue(MockResponse().setBody("[]"))
        server.enqueue(MockResponse().setBody("{"))

        assertThat(plugin.getProblems(bothEndpoints()))
            .containsExactly("imageEndpoint: invalid JSON response")
    }

    @Test
    fun `reports separate problems when both endpoints fail`() {
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setBody("""{"reaction":"thumbsup"}"""))

        assertThat(plugin.getProblems(bothEndpoints())).containsExactly(
            "textEndpoint: Reaction endpoint returned HTTP 503",
            "imageEndpoint: Expected an array of reaction names",
        )
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `reports timeout for the affected endpoint and checks both endpoints`(textTimesOut: Boolean) {
        val timeout = MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
        val success = MockResponse().setBody("[]")
        server.enqueue(if (textTimesOut) timeout else success)
        server.enqueue(if (textTimesOut) success else timeout)

        val endpointName = if (textTimesOut) "textEndpoint" else "imageEndpoint"
        assertThat(plugin.getProblems(bothEndpoints())).containsExactly("$endpointName: timed out after 5000 ms")
        assertThat(server.requestCount).isEqualTo(2)
    }

    private fun readConfiguration(yaml: String): ReactionPluginConfiguration =
        ObjectMapper(YAMLFactory()).findAndRegisterModules().readValue(yaml, ReactionPluginConfiguration::class.java)

    private fun bothEndpoints() = ReactionPluginConfiguration(
        reactionsEndpoint = server.url("/").toString(),
    )

    private fun assertPost(path: String, json: String) {
        val request = checkNotNull(server.takeRequest(1, TimeUnit.SECONDS)) { "No request received for $path" }
        assertThat(request.path).isEqualTo(path)
        assertThat(request.method).isEqualTo("POST")
        assertThat(request.getHeader("Content-Type")?.substringBefore(';')).isEqualTo("application/json")
        assertThat(jsonMapper.readTree(request.body.readUtf8())).isEqualTo(jsonMapper.readTree(json))
    }
}

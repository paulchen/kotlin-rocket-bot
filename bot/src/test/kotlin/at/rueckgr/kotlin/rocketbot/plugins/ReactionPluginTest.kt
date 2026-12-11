package at.rueckgr.kotlin.rocketbot.plugins

import at.rueckgr.kotlin.rocketbot.util.ReactionPluginConfiguration
import com.fasterxml.jackson.databind.ObjectMapper
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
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
    fun `skips health checks when no endpoints are configured`() {
        assertThat(plugin.getProblems(null)).isEmpty()
        assertThat(plugin.getProblems(ReactionPluginConfiguration(imageEndpoint = null, textEndpoint = null))).isEmpty()
        assertThat(server.requestCount).isZero()
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `checks only the configured endpoint`(textConfigured: Boolean) {
        server.enqueue(MockResponse().setBody("[]"))
        val configuration = ReactionPluginConfiguration(
            imageEndpoint = server.url("/image").toString().takeUnless { textConfigured },
            textEndpoint = server.url("/text").toString().takeIf { textConfigured },
        )

        assertThat(plugin.getProblems(configuration)).isEmpty()

        assertThat(server.requestCount).isEqualTo(1)
        val path = if (textConfigured) "/text" else "/image?keyword=health-check"
        assertThat(server.takeRequest(1, TimeUnit.SECONDS)?.path).isEqualTo(path)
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

    private fun bothEndpoints() = ReactionPluginConfiguration(
        imageEndpoint = server.url("/image").toString(),
        textEndpoint = server.url("/text").toString(),
    )

    private fun assertPost(path: String, json: String) {
        val request = checkNotNull(server.takeRequest(1, TimeUnit.SECONDS)) { "No request received for $path" }
        assertThat(request.path).isEqualTo(path)
        assertThat(request.method).isEqualTo("POST")
        assertThat(request.getHeader("Content-Type")).isEqualTo("application/json")
        assertThat(jsonMapper.readTree(request.body.readUtf8())).isEqualTo(jsonMapper.readTree(json))
    }
}

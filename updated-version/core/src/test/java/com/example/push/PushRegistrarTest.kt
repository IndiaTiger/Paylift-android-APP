package com.example.push

import com.example.api.ApiClient
import com.example.auth.InMemoryTokenStore
import com.example.auth.Tokens
import com.example.map.GoogleMapRenderer
import com.example.map.MapRenderers
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PushRegistrarTest {
    private class FakeProvider(var broken: Boolean = false) : PushTokenProvider {
        var deleted = 0
        override val isConfigured = true
        override suspend fun token() = if (broken) error("no Play services") else "device-token"
        override suspend fun deleteToken() { deleted++; if (broken) error("offline") }
    }

    private class MemoryOwner : PushOwnerStore { override var userId: String? = null }

    private val server = MockWebServer()
    private val provider = FakeProvider()
    private val owner = MemoryOwner()
    private lateinit var registrar: PushRegistrar

    private val me = """{"userId":"usr_1","phone":null,"role":"rider","name":"","email":"","emergencyContactName":"",
        "emergencyContactPhone":"","emergencyRelationship":"","autoDialSos":false}"""

    @Before fun setUp() {
        server.start()
        registrar = PushRegistrar(ApiClient(server.url("/").toString(), InMemoryTokenStore(Tokens("a", "r")), timeoutSeconds = 2), provider, owner)
    }

    @After fun tearDown() = server.shutdown()

    @Test
    fun `registers once per user and token, and unregisters before sign-out`() = runBlocking {
        server.enqueue(MockResponse().setBody(me))
        server.enqueue(MockResponse().setBody("""{"ok":true}"""))
        assertTrue(registrar.register())
        assertEquals("usr_1", owner.userId)
        server.enqueue(MockResponse().setBody(me))
        assertTrue(registrar.register())
        assertEquals(3, server.requestCount)

        server.enqueue(MockResponse().setBody("""{"ok":true}"""))
        registrar.unregister()
        assertEquals(listOf("/users/me", "/devices", "/users/me", "/devices/unregister"), (1..4).map { server.takeRequest().path })
        assertNull(owner.userId)
        assertEquals(1, provider.deleted)
    }

    @Test
    fun `failures never crash, and messages stay hidden after sign-out`() = runBlocking {
        server.enqueue(MockResponse().setBody(me))
        server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":{"code":"PUSH_PROVIDER_NOT_CONFIGURED","message":"x"}}"""))
        assertFalse(registrar.register())
        assertNull(owner.userId)

        owner.userId = "usr_1"
        provider.broken = true
        registrar.unregister()
        assertNull(owner.userId)
    }

    @Test
    fun `only complete messages for the signed-in user are accepted`() {
        val data = mapOf("userId" to "usr_1", "messageId" to "m", "title" to "T", "body" to "B")
        assertEquals(PushMessage("m", "T", "B"), PushMessage.parse(data, "usr_1"))
        assertNull(PushMessage.parse(data, "usr_2"))
        assertNull(PushMessage.parse(data, null))
        assertNull(PushMessage.parse(data - "title", "usr_1"))
    }

    @Test
    fun `map selection never uses demo tiles or incomplete settings in release`() {
        assertNull(MapRenderers.select("", "", "", allowDemoStyle = false))
        assertNull(MapRenderers.select("google", "", "https://tiles.test/s", allowDemoStyle = true))
        assertNull(MapRenderers.select("maplibre", "", "http://tiles.test/s", allowDemoStyle = false))
        assertNull(MapRenderers.select("typo", "key", "", allowDemoStyle = true))
        assertEquals("maplibre", MapRenderers.select("", "", "", allowDemoStyle = true)?.name)
        assertEquals("maplibre", MapRenderers.select("maplibre", "key", "https://tiles.test/s", allowDemoStyle = false)?.name)
        assertEquals(GoogleMapRenderer.name, MapRenderers.select("", "key", "https://tiles.test/s", allowDemoStyle = false)?.name)
    }
}

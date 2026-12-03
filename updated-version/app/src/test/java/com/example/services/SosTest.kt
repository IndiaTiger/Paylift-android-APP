package com.example.services

import com.example.api.ApiClient
import com.example.auth.InMemoryTokenStore
import com.example.auth.Tokens
import com.example.core.Outcome
import com.example.services.remote.RemoteSafetyService
import com.example.ui.screens.modals.sosContactMessage
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SosTest {
    private val server = MockWebServer()
    private lateinit var safety: RemoteSafetyService

    @Before fun setUp() {
        server.start()
        safety = RemoteSafetyService(ApiClient(server.url("/").toString(), InMemoryTokenStore(Tokens("a", "r")), timeoutSeconds = 1))
    }

    @After fun tearDown() = server.shutdown()

    private fun recorded(status: String) =
        MockResponse().setResponseCode(201).setBody("""{"sosId":"sos_1","contactStatus":"$status","contactPhoneEnding":"3210","emergencyServicesContacted":false}""")

    @Test
    fun `an uncertain alert is retried with the same key, and a new alert gets a new key`() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        assertTrue(safety.triggerSos(null, null, null) is Outcome.Failure)
        server.enqueue(recorded("ACCEPTED"))
        assertEquals(
            SosResult.Recorded("sos_1", SosContactStatus.ACCEPTED, "3210"),
            (safety.triggerSos(null, null, null) as Outcome.Success).value,
        )
        server.enqueue(recorded("ACCEPTED"))
        safety.triggerSos(null, null, null)
        val keys = (1..3).map { server.takeRequest().getHeader("Idempotency-Key") }
        assertEquals(keys[0], keys[1])
        assertNotEquals(keys[1], keys[2])
    }

    @Test
    fun `an unrecognised status is never shown as success`() = runBlocking {
        server.enqueue(recorded("SOMETHING_NEW"))
        val r = (safety.triggerSos(null, null, null) as Outcome.Success).value as SosResult.Recorded
        assertEquals(SosContactStatus.UNKNOWN, r.contact)
    }

    @Test
    fun `only confirmed delivery counts as reaching the contact`() {
        SosContactStatus.entries.forEach { status ->
            assertEquals(status.name, status == SosContactStatus.DELIVERED, sosContactMessage(status, "3210").second)
        }
        assertTrue(sosContactMessage(SosContactStatus.SIMULATED, null).first.startsWith("SIMULATED"))
    }
}

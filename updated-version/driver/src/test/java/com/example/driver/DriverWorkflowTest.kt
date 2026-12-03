package com.example.driver

import com.example.api.ApiClient
import com.example.api.dto.CancelRideBody
import com.example.api.dto.CreateOrderBody
import com.example.api.dto.PlaceDto
import com.example.api.dto.QuoteBody
import com.example.api.dto.RequestOtpBody
import com.example.api.dto.RequestRideBody
import com.example.api.dto.RideDto
import com.example.api.dto.TestCheckoutBody
import com.example.api.dto.VerifyOtpBody
import com.example.api.dto.VerifyPaymentBody
import com.example.auth.InMemoryTokenStore
import com.example.auth.Tokens
import com.example.core.Outcome
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.nio.file.Files

/**
 * The real driver app logic and a passenger client, synchronized only through the real backend,
 * which runs as a separate process WITHOUT the pilot simulator.
 */
class DriverWorkflowTest {
    companion object {
        private const val DRIVER_PHONE = "+910000000105"
        private var process: Process? = null
        private lateinit var baseUrl: String

        @BeforeClass @JvmStatic
        fun startBackend() {
            val nodeAvailable = runCatching { ProcessBuilder("node", "--version").start().waitFor() == 0 }.getOrDefault(false)
            assumeTrue("node is required", nodeAvailable)
            val port = ServerSocket(0).use { it.localPort }
            val data = Files.createTempDirectory("paylift-driver").toFile()
            val log = File(data, "server.log")
            val backend = listOf(File("../backend"), File("backend")).first { File(it, "src/server.js").exists() }
            val pb = ProcessBuilder("node", "--disable-warning=ExperimentalWarning", "src/server.js")
                .directory(backend).redirectErrorStream(true).redirectOutput(log)
            pb.environment().putAll(
                mapOf(
                    "NODE_ENV" to "test", "PORT" to "$port", "HOST" to "127.0.0.1", "DATABASE_FILE" to File(data, "d.db").absolutePath,
                    "AUTH_PROVIDER" to "dev", "PAYMENT_PROVIDER" to "test", "MAPS_PROVIDER" to "dev",
                    "DEV_PILOT_SIMULATOR" to "false", "DEMO_DRIVER_PHONE" to DRIVER_PHONE,
                )
            )
            process = pb.start()
            baseUrl = "http://127.0.0.1:$port/"
            val deadline = System.currentTimeMillis() + 20_000
            while (System.currentTimeMillis() < deadline) {
                if (runCatching { (URL(baseUrl + "health").openConnection() as HttpURLConnection).responseCode == 200 }.getOrDefault(false)) return
                Thread.sleep(200)
            }
            error("backend did not start: " + log.readText())
        }

        @AfterClass @JvmStatic
        fun stopBackend() {
            process?.destroy()
            process?.waitFor()
        }
    }

    private val pickup = PlaceDto("Clock Tower", "", 30.3255, 78.0436)
    private val dropoff = PlaceDto("Rajpur Road", "", 30.3580, 78.0720)

    private fun <T> Outcome<T>.ok(): T = when (this) {
        is Outcome.Success -> value
        is Outcome.Failure -> throw AssertionError("expected success, got $error")
    }

    private suspend fun passenger(phone: String): ApiClient {
        val tokens = InMemoryTokenStore()
        val c = ApiClient(baseUrl, tokens)
        val otp = c.call { requestOtp(RequestOtpBody(phone)) }.ok()
        val s = c.call { verifyOtp(VerifyOtpBody(phone, otp.requestId, otp.devOtp!!)) }.ok()
        tokens.write(Tokens(s.accessToken, s.refreshToken))
        val order = c.call { createPaymentOrder("k-$phone", CreateOrderBody(100_000)) }.ok()
        val paid = c.call { testCheckout(TestCheckoutBody(order.paymentId, "SUCCESS")) }.ok()
        c.call { verifyPayment(VerifyPaymentBody(order.paymentId, "SUCCESS", paid.providerPaymentId, paid.signature)) }.ok()
        return c
    }

    private suspend fun ApiClient.book(key: String): RideDto {
        val q = call { quote(QuoteBody("cab_mini", pickup, dropoff)) }.ok()
        return call { requestRide(key, RequestRideBody(q.quoteId, q.fare.totalPaise)) }.ok()
    }

    private suspend fun signedInDriver(): DriverController {
        val tokens = InMemoryTokenStore()
        val d = DriverController(ApiClient(baseUrl, tokens), tokens)
        d.requestOtp(DRIVER_PHONE)
        d.verifyOtp(d.state.value.otp!!.simulatedCode!!)
        assertNull(d.state.value.error)
        assertEquals("Demo Driver", d.state.value.profile?.name)
        return d
    }

    @Test
    fun `driver and passenger stay in sync for accept, reject, cancel and a full trip`() = runBlocking {
        val d = signedInDriver()
        d.setOnline(true, null)
        assertFalse(d.state.value.isOnline)
        assertNotNull(d.state.value.error)
        d.setOnline(true, 30.3256 to 78.0437)
        assertTrue(d.state.value.isOnline)

        // Reject: the passenger keeps searching, and this driver is not asked again.
        val first = passenger("+919822200001")
        val rejected = first.book("r1")
        d.refresh()
        assertEquals(rejected.rideId, d.state.value.ride?.rideId)
        d.reject()
        assertNull(d.state.value.ride)
        assertEquals("SEARCHING", first.call { ride(rejected.rideId) }.ok().status)
        first.call { cancelRide(rejected.rideId, CancelRideBody(null)) }.ok()

        // The passenger cancels after the driver accepted.
        val second = passenger("+919822200002")
        val cancelled = second.book("r2")
        d.refresh()
        d.perform(DriverAction.ACCEPT)
        second.call { cancelRide(cancelled.rideId, CancelRideBody(null)) }.ok()
        d.perform(DriverAction.ARRIVING)
        assertNotNull("the backend refused the outdated action", d.state.value.error)
        assertNull("and the driver sees the cancellation", d.state.value.ride)

        // Full trip.
        val third = passenger("+919822200003")
        val ride = third.book("r3")
        suspend fun seen() = third.call { ride(ride.rideId) }.ok()
        d.refresh()
        assertNull("only the passenger has the code", d.state.value.ride?.startOtp)
        for ((action, status) in listOf(DriverAction.ACCEPT to "PILOT_ACCEPTED", DriverAction.ARRIVING to "PILOT_ARRIVING", DriverAction.ARRIVED to "ARRIVED")) {
            assertEquals(action, DriverAction.next(d.state.value.ride?.status))
            d.perform(action)
            assertEquals(status, seen().status)
            assertEquals(status, d.state.value.ride?.status)
        }
        d.sendMessage("I'm here")
        assertEquals("I'm here", third.call { messages(ride.rideId) }.ok().messages.single().body)

        val code = ride.startOtp!!
        d.verifyStartCode(if (code == "0000") "0001" else "0000")
        assertEquals("ARRIVED", seen().status)
        d.verifyStartCode(code)
        d.perform(DriverAction.START)
        assertTrue(d.sendLocation(30.34, 78.06))
        assertEquals(30.34, seen().pilot!!.location!!.lat, 0.0001)
        d.perform(DriverAction.COMPLETE)

        val done = seen()
        assertEquals("COMPLETED", done.status)
        assertEquals(ride.fareTotalPaise, done.chargedPaise)
        assertNull(done.pilot!!.location)
        val wallet = third.call { wallet() }.ok()
        assertEquals(100_000L - ride.fareTotalPaise, wallet.balancePaise)
        assertEquals(0L, wallet.heldPaise)
        assertEquals(ride.fare.pilotEarningPaise, d.state.value.trips.first { it.rideId == ride.rideId }.earningPaise)

        d.signOut()
        assertFalse(d.state.value.signedIn)
    }

    @Test
    fun `numbers that are not registered drivers cannot sign in`() = runBlocking {
        val tokens = InMemoryTokenStore()
        val d = DriverController(ApiClient(baseUrl, tokens), tokens)
        d.requestOtp("98222 00009")
        assertEquals("+919822200009", d.state.value.otp?.phone)
        d.verifyOtp(d.state.value.otp!!.simulatedCode!!)
        assertFalse(d.state.value.signedIn)
        assertNull(tokens.read())
        assertTrue(d.state.value.error!!.contains("not registered"))
    }

    @Test
    fun `network loss keeps the session and marks the screen as out of date`() = runBlocking {
        val server = MockWebServer()
        server.start()
        val tokens = InMemoryTokenStore(Tokens("a", "r"))
        val d = DriverController(ApiClient(server.url("/").toString(), tokens, timeoutSeconds = 2), tokens)
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(500))
        d.refresh()
        assertTrue(d.state.value.stale)
        server.shutdown()
        d.signOut()
        assertTrue("sign-out waits until the backend knows the driver is offline", d.state.value.signedIn)
        assertNotNull(tokens.read())
    }
}

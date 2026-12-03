package com.example.driver

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.api.dto.RideDto
import com.example.map.GeoPoint
import com.example.map.LocalMapRenderer
import com.example.map.MapScene
import com.example.map.MarkerKind
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the screen can ask for. Kept separate so the UI can be tested without Android services. */
class DriverCallbacks(
    val requestOtp: (String) -> Unit = {},
    val verifyOtp: (String) -> Unit = {},
    val changeNumber: () -> Unit = {},
    val setOnline: (Boolean) -> Unit = {},
    val perform: (DriverAction) -> Unit = {},
    val reject: () -> Unit = {},
    val verifyStartCode: (String) -> Unit = {},
    val cancelRide: () -> Unit = {},
    val sendMessage: (String) -> Unit = {},
    val signOut: () -> Unit = {},
)

class DriverActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as DriverApplication
        val controller = app.controller
        // App scope: rotating or closing the screen must not cancel a ride action halfway.
        fun run(block: suspend () -> Unit) { app.scope.launch { block() } }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { controller.registerPush() }
                while (true) {
                    controller.refresh()
                    delay(3_000)
                }
            }
        }

        setContent {
            val state by controller.state.collectAsStateWithLifecycle()
            // Also restarts location sharing if the app was killed while the driver was online.
            LaunchedEffect(state.isOnline) { if (state.isOnline) DriverLocationService.start(this@DriverActivity) }

            fun goOnline() = run { controller.setOnline(true, DriverLocation.current(this@DriverActivity)) }
            val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
                goOnline() // without permission there is no location, and the driver is told why
            }
            val callbacks = DriverCallbacks(
                requestOtp = { run { controller.requestOtp(it) } },
                verifyOtp = { run { controller.verifyOtp(it) } },
                changeNumber = controller::changeNumber,
                setOnline = { online ->
                    when {
                        !online -> run { controller.setOnline(false) }
                        DriverLocation.hasPermission(this) -> goOnline()
                        else -> permissions.launch(
                            buildList {
                                add(Manifest.permission.ACCESS_FINE_LOCATION)
                                add(Manifest.permission.ACCESS_COARSE_LOCATION)
                                if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                            }.toTypedArray()
                        )
                    }
                },
                perform = { run { controller.perform(it) } },
                reject = { run { controller.reject() } },
                verifyStartCode = { run { controller.verifyStartCode(it) } },
                cancelRide = { run { controller.cancelRide() } },
                sendMessage = { run { controller.sendMessage(it) } },
                signOut = { run { controller.signOut() } },
            )
            CompositionLocalProvider(LocalMapRenderer provides app.mapRenderer) {
                DriverScreen(state, callbacks)
            }
        }
    }
}

private val DriverColors = lightColorScheme(
    primary = Color(0xFF1267E8),
    secondary = Color(0xFF073B8F),
    background = Color(0xFFF8FAFC),
    error = Color(0xFFD32F2F),
)

private fun rupees(paise: Long) = "₹%.2f".format(paise / 100.0)

@Composable
fun DriverScreen(state: DriverState, on: DriverCallbacks) {
    MaterialTheme(colorScheme = DriverColors) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("PayLift Driver", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.secondary)
                if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("error")) }
                if (state.stale) Text("Can't reach PayLift. This may be out of date.", color = MaterialTheme.colorScheme.error)
                val ride = state.ride
                when {
                    !state.signedIn -> SignIn(state, on)
                    ride != null -> RideView(ride, state, on)
                    else -> Home(state, on)
                }
            }
        }
    }
}

@Composable
private fun SignIn(state: DriverState, on: DriverCallbacks) {
    val otp = state.otp
    // Keyed by request, so the phone number is never reused as the code.
    var text by rememberSaveable(otp?.requestId) { mutableStateOf("") }
    Text(if (otp == null) "Sign in with your registered driver number." else "Enter the 6-digit code for ${otp.phone}.")
    OutlinedTextField(
        value = text,
        onValueChange = { text = it.take(16) },
        label = { Text(if (otp == null) "Mobile number" else "6-digit code") },
        keyboardOptions = KeyboardOptions(keyboardType = if (otp == null) KeyboardType.Phone else KeyboardType.NumberPassword),
        singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag("sign_in_input"),
    )
    otp?.simulatedCode?.let { Text("Simulated OTP, no SMS was sent. Code: $it", modifier = Modifier.testTag("simulated_otp")) }
    Button(
        onClick = { if (otp == null) on.requestOtp(text) else on.verifyOtp(text) },
        enabled = !state.busy && text.isNotBlank(),
        modifier = Modifier.fillMaxWidth(),
    ) { Text(if (otp == null) "Send code" else "Sign in") }
    if (otp != null) TextButton(onClick = on.changeNumber) { Text("Change number") }
}

@Composable
private fun Home(state: DriverState, on: DriverCallbacks) {
    val profile = state.profile
    if (profile == null) {
        Text("Loading your profile…")
    } else {
        Text(profile.name, style = MaterialTheme.typography.titleLarge)
        Text("${profile.vehicleModel} · ${profile.licensePlate} · ${profile.totalTrips} trips")
        Text(
            if (state.isOnline) "You're online. Waiting for ride requests." else "You're offline.",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("availability"),
        )
        Button(onClick = { on.setOnline(!state.isOnline) }, enabled = !state.busy, modifier = Modifier.fillMaxWidth().testTag("toggle_online")) {
            Text(if (state.isOnline) "Go offline" else "Go online")
        }
        Text("Recent trips", style = MaterialTheme.typography.titleMedium)
        Text("Earnings are your share of the fare. Payouts aren't handled in this app.", style = MaterialTheme.typography.bodySmall)
        if (state.trips.isEmpty()) Text("No trips yet.")
        state.trips.forEach { trip ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text("${trip.pickupName} → ${trip.dropoffName}")
                    Text("${trip.status.lowercase().replaceFirstChar(Char::uppercase)} · ${rupees(trip.earningPaise)}")
                }
            }
        }
    }
    OutlinedButton(onClick = on.signOut, enabled = !state.busy) { Text("Sign out") }
}

@Composable
private fun RideView(ride: RideDto, state: DriverState, on: DriverCallbacks) {
    val isOffer = ride.status == "ASSIGNED"
    Text(if (isOffer) "New ride request" else statusText(ride.status), style = MaterialTheme.typography.titleLarge, modifier = Modifier.testTag("ride_status"))
    LocalMapRenderer.current?.Map(
        scene = MapScene(
            markers = buildMap {
                put(MarkerKind.PICKUP, GeoPoint(ride.pickup.lat, ride.pickup.lng))
                put(MarkerKind.DROPOFF, GeoPoint(ride.dropoff.lat, ride.dropoff.lng))
                ride.pilot?.location?.let { put(MarkerKind.PILOT, GeoPoint(it.lat, it.lng)) }
            },
            route = ride.route.polyline.map { GeoPoint(it.lat, it.lng) },
        ),
        onLongPress = null,
        modifier = Modifier.fillMaxWidth().height(240.dp),
    )
    ride.riderName?.let { Text("Passenger: $it") }
    Text("Pickup: ${ride.pickup.name}")
    Text("Destination: ${ride.dropoff.name}")
    Text("%.1f km · %d min · You earn %s".format(ride.distanceMeters / 1000.0, ride.durationMinutes, rupees(ride.fare.pilotEarningPaise)))

    if (ride.status == "ARRIVED") {
        var code by rememberSaveable(ride.rideId) { mutableStateOf("") }
        OutlinedTextField(
            value = code,
            onValueChange = { code = it.filter(Char::isDigit).take(4) },
            label = { Text("Passenger's 4-digit start code") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("start_code"),
        )
        Button(onClick = { on.verifyStartCode(code) }, enabled = !state.busy && code.length == 4, modifier = Modifier.fillMaxWidth()) {
            Text("Check code")
        }
    }
    DriverAction.next(ride.status)?.let { next ->
        Button(onClick = { on.perform(next) }, enabled = !state.busy, modifier = Modifier.fillMaxWidth().testTag("next_action")) { Text(next.label) }
    }
    if (isOffer) {
        OutlinedButton(onClick = on.reject, enabled = !state.busy, modifier = Modifier.fillMaxWidth().testTag("reject")) { Text("Reject") }
        return
    }
    if (ride.status in setOf("PILOT_ACCEPTED", "PILOT_ARRIVING", "ARRIVED")) {
        var confirming by rememberSaveable(ride.rideId) { mutableStateOf(false) }
        TextButton(onClick = { if (confirming) on.cancelRide() else confirming = true }, enabled = !state.busy) {
            Text(if (confirming) "Tap again to give up this ride" else "Cancel this ride", color = MaterialTheme.colorScheme.error)
        }
    }
    Messages(ride, state, on)
}

@Composable
private fun Messages(ride: RideDto, state: DriverState, on: DriverCallbacks) {
    var text by rememberSaveable(ride.rideId) { mutableStateOf("") }
    Text("Messages", style = MaterialTheme.typography.titleMedium)
    state.messages.takeLast(20).forEach { Text("${if (it.senderRole == "pilot") "You" else "Passenger"}: ${it.body}") }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(text, { text = it.take(500) }, label = { Text("Message") }, modifier = Modifier.weight(1f))
        Button(onClick = { on.sendMessage(text); text = "" }, enabled = !state.busy && text.isNotBlank()) { Text("Send") }
    }
}

private fun statusText(status: String) = when (status) {
    "PILOT_ACCEPTED" -> "Ride accepted"
    "PILOT_ARRIVING" -> "Driving to pickup"
    "ARRIVED" -> "Waiting for passenger"
    "OTP_VERIFIED" -> "Code confirmed"
    "IN_PROGRESS" -> "Trip in progress"
    else -> status
}

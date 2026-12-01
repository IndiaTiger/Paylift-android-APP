package com.example.driver

import com.example.api.ApiClient
import com.example.api.PayLiftApi
import com.example.api.dto.AvailabilityBody
import com.example.api.dto.CancelRideBody
import com.example.api.dto.LatLngDto
import com.example.api.dto.MessageDto
import com.example.api.dto.NewMessageBody
import com.example.api.dto.PilotProfileDto
import com.example.api.dto.PilotTripDto
import com.example.api.dto.RefreshBody
import com.example.api.dto.RequestOtpBody
import com.example.api.dto.RideDto
import com.example.api.dto.VerifyOtpBody
import com.example.api.dto.VerifyStartOtpBody
import com.example.auth.TokenStore
import com.example.auth.Tokens
import com.example.core.AppError
import com.example.core.Outcome
import com.example.push.PushRegistrar
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class OtpStep(val phone: String, val requestId: String, val simulatedCode: String?)

data class DriverState(
    val signedIn: Boolean,
    val otp: OtpStep? = null,
    val profile: PilotProfileDto? = null,
    val ride: RideDto? = null,
    val messages: List<MessageDto> = emptyList(),
    val trips: List<PilotTripDto> = emptyList(),
    val busy: Boolean = false,
    val error: String? = null,
    /** True when the last refresh failed, so the screen may be out of date. */
    val stale: Boolean = false,
) {
    val isOnline get() = profile?.status == "AVAILABLE" || profile?.status == "BUSY"
}

/** The next step a driver can take. The backend checks every one of these again. */
enum class DriverAction(val from: String, val label: String) {
    ACCEPT("ASSIGNED", "Accept ride"),
    ARRIVING("PILOT_ACCEPTED", "Start driving to pickup"),
    ARRIVED("PILOT_ARRIVING", "I've arrived"),
    START("OTP_VERIFIED", "Start trip"),
    COMPLETE("IN_PROGRESS", "Complete trip");

    companion object {
        fun next(status: String?) = entries.firstOrNull { it.from == status }
    }
}

/**
 * Driver app logic, without Android types. It never changes ride state itself: each action asks
 * the backend and then reloads, so the driver and passenger always see the same ride.
 */
class DriverController(
    private val client: ApiClient,
    private val tokens: TokenStore,
    private val push: PushRegistrar? = null,
) {
    private val _state = MutableStateFlow(DriverState(signedIn = tokens.read() != null))
    val state: StateFlow<DriverState> = _state.asStateFlow()
    private val actions = Mutex()
    private val refreshes = Mutex()

    // ---------------------------------------------------------------- Sign-in
    suspend fun requestOtp(input: String) = action {
        val digits = input.filter { it.isDigit() || it == '+' }
        val phone = if (digits.startsWith("+")) digits else "+91$digits"
        when (val r = client.call { requestOtp(RequestOtpBody(phone)) }) {
            is Outcome.Success -> _state.update { it.copy(otp = OtpStep(phone, r.value.requestId, r.value.devOtp)) }
            is Outcome.Failure -> fail(r.error)
        }
    }

    suspend fun verifyOtp(code: String) = action {
        val step = _state.value.otp ?: return@action
        when (val r = client.call { verifyOtp(VerifyOtpBody(step.phone, step.requestId, code, app = "driver")) }) {
            is Outcome.Success -> {
                tokens.write(Tokens(r.value.accessToken, r.value.refreshToken))
                _state.value = DriverState(signedIn = true, busy = true)
                reload()
                push?.register()
            }
            // A wrong code also returns 401, but it is not an expired session.
            is Outcome.Failure -> if (r.error is AppError.Unauthorized) show("Incorrect or expired code") else fail(r.error)
        }
    }

    fun changeNumber() = _state.update { it.copy(otp = null, error = null) }

    /** Goes offline first, so a signed-out driver is never offered rides. */
    suspend fun signOut() = action {
        if (_state.value.ride != null) {
            show("Finish or cancel your current ride before signing out")
            return@action
        }
        val offline = client.call { setPilotAvailability(AvailabilityBody("OFFLINE")) }
        if (offline is Outcome.Failure && offline.error !is AppError.Unauthorized) {
            fail(offline.error)
            reload()
            return@action
        }
        push?.unregister()
        tokens.read()?.let { t -> client.call { logout(RefreshBody(t.refreshToken)) } }
        tokens.clear()
        _state.value = DriverState(signedIn = false)
    }

    suspend fun onSessionExpired() {
        tokens.clear()
        push?.onSessionExpired()
        _state.value = DriverState(signedIn = false, error = AppError.Unauthorized.message)
    }

    // ---------------------------------------------------------------- Availability
    /** Going online needs a current location, which is sent first. */
    suspend fun setOnline(online: Boolean, location: Pair<Double, Double>? = null) = action {
        if (online) {
            if (location == null) {
                show("Turn on location to go online")
                return@action
            }
            val sent = client.call { updatePilotLocation(LatLngDto(location.first, location.second)) }
            if (sent is Outcome.Failure) {
                fail(sent.error)
                return@action
            }
        }
        val r = client.call { setPilotAvailability(AvailabilityBody(if (online) "AVAILABLE" else "OFFLINE")) }
        if (r is Outcome.Failure) fail(r.error)
        reload()
    }

    suspend fun sendLocation(lat: Double, lng: Double): Boolean =
        client.call { updatePilotLocation(LatLngDto(lat, lng)) } is Outcome.Success

    // ---------------------------------------------------------------- Ride
    suspend fun perform(step: DriverAction) = rideCall { id ->
        when (step) {
            DriverAction.ACCEPT -> acceptRide(id)
            DriverAction.ARRIVING -> markArriving(id)
            DriverAction.ARRIVED -> markArrived(id)
            DriverAction.START -> startRide(id)
            DriverAction.COMPLETE -> completeRide(id)
        }
    }

    suspend fun reject() = rideCall { rejectRide(it) }
    suspend fun verifyStartCode(code: String) = rideCall { verifyStartOtp(it, VerifyStartOtpBody(code)) }
    suspend fun cancelRide() = rideCall { cancelRide(it, CancelRideBody("Driver cancelled")) }
    suspend fun sendMessage(text: String) {
        if (text.isNotBlank()) rideCall { sendMessage(it, NewMessageBody(text.trim().take(500))) }
    }

    private suspend fun rideCall(block: suspend PayLiftApi.(String) -> Any) = action {
        val id = _state.value.ride?.rideId ?: return@action
        val r = client.call { block(id) }
        if (r is Outcome.Failure) fail(r.error)
        // Always reload. After a lost reply or a passenger cancellation this shows what really happened.
        reload()
    }

    // ---------------------------------------------------------------- Sync
    suspend fun refresh() {
        if (_state.value.signedIn) reload()
    }

    private suspend fun reload() = refreshes.withLock {
        val profile = client.call { pilotProfile() }
        val active = client.call { activeRide() }
        if (!_state.value.signedIn) return@withLock
        if (profile !is Outcome.Success || active !is Outcome.Success) {
            // Keep the last known ride on screen while offline, marked as possibly out of date.
            _state.update { it.copy(stale = true) }
            return@withLock
        }
        val ride = active.value.ride
        val messages = ride?.let { (client.call { messages(it.rideId) } as? Outcome.Success)?.value?.messages }
        val needTrips = ride == null && (_state.value.ride != null || _state.value.profile == null)
        val trips = if (needTrips) (client.call { pilotHistory() } as? Outcome.Success)?.value?.rides else null
        _state.update {
            if (!it.signedIn) it
            else it.copy(
                profile = profile.value,
                ride = ride,
                messages = messages ?: if (ride?.rideId == it.ride?.rideId) it.messages else emptyList(),
                trips = trips ?: it.trips,
                stale = false,
            )
        }
    }

    suspend fun registerPush() {
        if (_state.value.signedIn) push?.register()
    }

    /** One action at a time. A second tap is ignored instead of being queued. */
    private suspend fun action(block: suspend () -> Unit) {
        if (!actions.tryLock()) return
        try {
            _state.update { it.copy(busy = true, error = null) }
            block()
        } finally {
            _state.update { it.copy(busy = false) }
            actions.unlock()
        }
    }

    private suspend fun fail(error: AppError) {
        if (error is AppError.Unauthorized) onSessionExpired() else show(error.message)
    }

    private fun show(message: String) = _state.update { it.copy(error = message) }
}

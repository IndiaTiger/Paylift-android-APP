package com.example.push

import com.example.api.ApiClient
import com.example.api.dto.DeviceBody
import com.example.core.Outcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Issues this device's push token. Implement it to replace Firebase with another provider. */
interface PushTokenProvider {
    val isConfigured: Boolean
    suspend fun token(): String
    suspend fun deleteToken()
}

object NoPushProvider : PushTokenProvider {
    override val isConfigured = false
    override suspend fun token(): String = error("Push is not configured")
    override suspend fun deleteToken() = Unit
}

/** Remembers which user this device is registered for, so nobody else's messages are shown. */
interface PushOwnerStore {
    var userId: String?
}

/** Tells the running app to refresh. Pushes carry no state: the backend is the source of truth. */
object PushEvents {
    private val _refresh = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val refresh: SharedFlow<Unit> = _refresh.asSharedFlow()
    fun requestRefresh() { _refresh.tryEmit(Unit) }
}

/** Links this device to the signed-in user. Every failure is non-fatal: the apps also poll. */
class PushRegistrar(
    private val client: ApiClient,
    private val provider: PushTokenProvider,
    private val owner: PushOwnerStore,
) {
    val isConfigured: Boolean get() = provider.isConfigured
    private val mutex = Mutex()
    private var registered: Pair<String, String>? = null

    /** Returns true once the backend has accepted this device. */
    suspend fun register(): Boolean = mutex.withLock {
        if (!provider.isConfigured) return@withLock false
        val me = client.call { me() } as? Outcome.Success ?: return@withLock false
        val token = quietly { provider.token() } ?: return@withLock false
        val current = me.value.userId to token
        if (registered == current && owner.userId == current.first) return@withLock true
        if (client.call { registerDevice(DeviceBody(token)) } !is Outcome.Success) return@withLock false
        owner.userId = current.first
        registered = current
        true
    }

    /** Call before signing out, while the session still works. */
    suspend fun unregister() = mutex.withLock {
        val wasRegistered = owner.userId != null
        owner.userId = null // first, so messages stop showing even if the calls below fail
        registered = null
        if (provider.isConfigured && wasRegistered) {
            quietly { provider.token() }?.let { token -> client.call { unregisterDevice(DeviceBody(token)) } }
            quietly { provider.deleteToken() }
        }
        Unit
    }

    /** The session ended on the server, so only this device can be cleaned up. */
    suspend fun onSessionExpired() = mutex.withLock {
        owner.userId = null
        registered = null
        if (provider.isConfigured) quietly { provider.deleteToken() }
        Unit
    }

    private suspend fun <T> quietly(block: suspend () -> T): T? = try {
        block()
    } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        null
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}

/** A validated push payload, or null if it is malformed or meant for another user. */
data class PushMessage(val messageId: String, val title: String, val body: String) {
    companion object {
        fun parse(data: Map<String, String>, ownerId: String?): PushMessage? {
            if (ownerId == null || data["userId"] != ownerId) return null
            return PushMessage(data["messageId"] ?: return null, data["title"] ?: return null, data["body"] ?: return null)
        }
    }
}

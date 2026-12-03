package com.example.driver

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.api.ApiClient
import com.example.auth.KeystoreTokenStore
import com.example.map.MapRenderer
import com.example.map.MapRenderers
import com.example.push.FirebasePushProvider
import com.example.push.FirebaseSettings
import com.example.push.PrefsPushOwnerStore
import com.example.push.PushEvents
import com.example.push.PushRegistrar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

class DriverApplication : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    lateinit var controller: DriverController
        private set
    var mapRenderer: MapRenderer? = null
        private set

    override fun onCreate() {
        super.onCreate()
        val url = BuildConfig.BACKEND_BASE_URL.ifBlank { BuildConfig.DEV_BACKEND_BASE_URL }
        val tokens = KeystoreTokenStore(this)
        val client = ApiClient(if (url.isBlank() || url.endsWith("/")) url else "$url/", tokens)
        val firebase = FirebaseSettings(
            BuildConfig.DRIVER_FIREBASE_APP_ID, BuildConfig.FIREBASE_API_KEY, BuildConfig.FIREBASE_PROJECT_ID, BuildConfig.FIREBASE_SENDER_ID,
        )
        controller = DriverController(client, tokens, PushRegistrar(client, FirebasePushProvider.create(this, firebase), PrefsPushOwnerStore(this)))
        mapRenderer = MapRenderers.select(
            BuildConfig.MAP_PROVIDER, BuildConfig.MAPS_API_KEY, BuildConfig.MAP_STYLE_URL, allowDemoStyle = BuildConfig.DEBUG,
        )
        scope.launch { client.sessionExpired.collect { controller.onSessionExpired() } }
        scope.launch { PushEvents.refresh.collect { controller.refresh(); controller.registerPush() } }
    }
}

object DriverLocation {
    fun hasPermission(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun providers(manager: LocationManager): List<String> =
        listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).filter { it in manager.allProviders && manager.isProviderEnabled(it) }

    /** A position from now or the last minute, or null. Never an older one. */
    @SuppressLint("MissingPermission")
    suspend fun current(context: Context): Pair<Double, Double>? {
        if (!hasPermission(context)) return null
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val enabled = providers(manager)
        val recent = enabled.mapNotNull { manager.getLastKnownLocation(it) }
            .filter { System.currentTimeMillis() - it.time < 60_000 }
            .maxByOrNull { it.time }
        val fix = recent ?: withTimeoutOrNull(15_000) { nextFix(manager, enabled) }
        return fix?.let { it.latitude to it.longitude }
    }

    @SuppressLint("MissingPermission")
    private suspend fun nextFix(manager: LocationManager, enabled: List<String>): Location? {
        if (enabled.isEmpty()) return null
        return suspendCancellableCoroutine { cont ->
            val listener = object : SafeListener() {
                override fun onLocationChanged(location: Location) {
                    manager.removeUpdates(this)
                    if (cont.isActive) cont.resume(location)
                }
            }
            cont.invokeOnCancellation { manager.removeUpdates(listener) }
            enabled.forEach { manager.requestLocationUpdates(it, 0L, 0f, listener, Looper.getMainLooper()) }
        }
    }
}

/** Android versions before 11 call these methods, and crash if they are missing. */
abstract class SafeListener : LocationListener {
    override fun onProviderEnabled(provider: String) = Unit
    override fun onProviderDisabled(provider: String) = Unit
    @Deprecated("Called by Android 9 and older")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
}

/**
 * Sends location and refreshes rides while the driver is online. If Android stops it, updates
 * stop too, and the backend soon stops offering rides because the location is out of date.
 */
class DriverLocationService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val manager by lazy { getSystemService(LOCATION_SERVICE) as LocationManager }
    private var latest: Location? = null
    private var running = false

    private val listener = object : SafeListener() {
        override fun onLocationChanged(location: Location) { latest = location }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("MissingPermission")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (running) return START_NOT_STICKY
        try {
            val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), type)
            if (!DriverLocation.hasPermission(this)) throw SecurityException("Location permission was removed")
            DriverLocation.providers(manager).forEach { manager.requestLocationUpdates(it, 5_000L, 0f, listener, Looper.getMainLooper()) }
        } catch (_: RuntimeException) {
            // Permission was removed, or Android refused a background start.
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        scope.launch { run() }
        return START_NOT_STICKY
    }

    private suspend fun run() {
        val controller = (application as DriverApplication).controller
        while (true) {
            // Only fresh positions are sent, so the backend never treats an old one as current.
            latest?.takeIf { System.currentTimeMillis() - it.time < 30_000 }?.let { controller.sendLocation(it.latitude, it.longitude) }
            controller.refresh()
            val s = controller.state.value
            // profile is null only before the first load
            if (!s.signedIn || (s.profile != null && !s.isOnline)) break
            delay(5_000)
        }
        stopSelf()
    }

    override fun onDestroy() {
        manager.removeUpdates(listener)
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(): Notification {
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel(CHANNEL, "Online status", NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, DriverActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_driver)
            .setContentTitle("You're online")
            .setContentText("Sharing your location with PayLift")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "online"
        private const val NOTIFICATION_ID = 1

        /** Call while the app is visible; Android blocks most background starts. */
        fun start(context: Context) {
            if (!DriverLocation.hasPermission(context)) return
            try {
                ContextCompat.startForegroundService(context, Intent(context, DriverLocationService::class.java))
            } catch (_: IllegalStateException) {
                // The app moved to the background first. It starts again when the app is next opened.
            }
        }
    }
}

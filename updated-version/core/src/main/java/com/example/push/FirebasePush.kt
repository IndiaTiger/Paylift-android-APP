package com.example.push

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.tasks.Task
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Public Firebase client values. The private service account key stays on the backend. */
data class FirebaseSettings(val appId: String, val apiKey: String, val projectId: String, val senderId: String) {
    val isComplete get() = listOf(appId, apiKey, projectId, senderId).all { it.isNotBlank() }
}

/** Uses Firebase with values from build configuration, so google-services.json is not needed. */
class FirebasePushProvider private constructor() : PushTokenProvider {
    override val isConfigured = true

    override suspend fun token(): String = FirebaseMessaging.getInstance().token.await()!!
    override suspend fun deleteToken() { FirebaseMessaging.getInstance().deleteToken().await() }

    private suspend fun <T> Task<T>.await(): T? = withTimeout(10_000) {
        suspendCancellableCoroutine { cont ->
            addOnCompleteListener { task ->
                if (!cont.isActive) return@addOnCompleteListener
                val error = task.exception
                when {
                    error != null -> cont.resumeWithException(error)
                    task.isCanceled -> cont.resumeWithException(IllegalStateException("Firebase task cancelled"))
                    else -> cont.resume(task.result)
                }
            }
        }
    }

    companion object {
        /** Call from Application.onCreate: a push can start the process without opening a screen. */
        fun create(context: Context, settings: FirebaseSettings): PushTokenProvider {
            if (!settings.isComplete) return NoPushProvider
            val app = context.applicationContext
            return try {
                if (FirebaseApp.getApps(app).isEmpty()) {
                    FirebaseApp.initializeApp(
                        app,
                        FirebaseOptions.Builder().setApplicationId(settings.appId).setApiKey(settings.apiKey)
                            .setProjectId(settings.projectId).setGcmSenderId(settings.senderId).build(),
                    )
                }
                FirebasePushProvider()
            } catch (_: RuntimeException) {
                NoPushProvider // unusable values: the app works without push
            }
        }
    }
}

class PrefsPushOwnerStore(context: Context) : PushOwnerStore {
    private val prefs = context.applicationContext.getSharedPreferences("paylift_push", Context.MODE_PRIVATE)
    override var userId: String?
        get() = prefs.getString("owner", null)
        @SuppressLint("ApplySharedPref") // must be saved before sign-out continues
        set(value) { prefs.edit().putString("owner", value).commit() }
}

class PushMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) = PushEvents.requestRefresh() // the refresh registers it again

    override fun onMessageReceived(message: RemoteMessage) {
        val push = PushMessage.parse(message.data, PrefsPushOwnerStore(this).userId) ?: return
        PushEvents.requestRefresh()
        show(push)
    }

    @SuppressLint("MissingPermission") // checked first on API 33+; not needed below
    private fun show(push: PushMessage) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel(CHANNEL, "Ride updates", NotificationManager.IMPORTANCE_HIGH))
        }
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(push.title)
            .setContentText(push.body)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        // Tagging with the message id means a message sent twice appears only once.
        NotificationManagerCompat.from(this).notify(push.messageId, 1, notification)
    }

    private companion object { const val CHANNEL = "ride_updates" }
}

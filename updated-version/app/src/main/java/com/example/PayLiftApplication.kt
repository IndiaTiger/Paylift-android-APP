package com.example

import android.app.Application
import com.example.config.AppConfig
import com.example.push.FirebasePushProvider

class PayLiftApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // The offline demo build never connects to Firebase.
        val config = AppConfig.fromBuildConfig()
        if (!config.demoMode) FirebasePushProvider.create(this, config.firebase)
    }
}

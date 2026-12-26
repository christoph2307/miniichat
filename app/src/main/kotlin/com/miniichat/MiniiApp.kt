package com.miniichat

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import com.miniichat.util.AppLocale

/** Texts made outside the activity (notifications, messages, generated notes) follow the app language too. */
class MiniiApp : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        AppLocale.init(base)
    }

    override fun getResources(): Resources {
        val original = super.getResources()
        return baseContext?.let { AppLocale.resources(it, original) } ?: original
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        AppLocale.systemChanged(newConfig)
    }
}

package dev.cluvex.zedsecure

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import coil3.svg.SvgDecoder
import dev.cluvex.zedsecure.core.VpnManager
import dev.cluvex.zedsecure.core.XrayController
import dev.cluvex.zedsecure.core.platform.LocaleManager
import dev.cluvex.zedsecure.data.settings.SettingsRepository
import dev.cluvex.zedsecure.di.AppContainer

class ZedSecureApp : Application(), SingletonImageLoader.Factory {
    lateinit var container: AppContainer
        private set

    private var startedActivities = 0

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(LocaleManager.wrap(base, SettingsRepository.readLanguageTag(base)))
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        LocaleManager.reassert(SettingsRepository.readLanguageTag(this))
    }

    override fun onCreate() {
        super.onCreate()
        dev.cluvex.zedsecure.core.PlatformHttpGuard.install()

        // Foreground signal for the VPN stats loop: it ticks every
        // second only while an activity is started (see PowerPolicy).
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                startedActivities++
                if (startedActivities == 1) {
                    VpnManager.appInForeground = true
                    VpnManager.onAppForegrounded?.invoke()
                }
            }

            override fun onActivityStopped(activity: Activity) {
                if (startedActivities > 0) startedActivities--
                if (startedActivities == 0) VpnManager.appInForeground = false
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })

        container = AppContainer(this)

        // Lazy Xray warm-up: only remember the context here. Loading
        // the Go core on every app open costs RAM/CPU even when the
        // user never connects; XrayController.ready() initializes on
        // first real use (connect, real-delay ping), and the VPN
        // service still warms up when a connection is imminent.
        XrayController.rememberContext(this)
        runCatching {
            getSystemService(android.app.NotificationManager::class.java)
                ?.cancel(dev.cluvex.zedsecure.core.VpnNotifications.NOTIFICATION_ID)
        }
        runCatching { dev.cluvex.zedsecure.core.Ikev2Controller.reconcileAtLaunch(this) }
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components { add(SvgDecoder.Factory()) }
            // Coil's default memory cache is a quarter of the heap;
            // this app only loads flags and app icons, so cap it.
            // Evicted entries are simply decoded again.
            .memoryCache { MemoryCache.Builder().maxSizeBytes(IMAGE_MEMORY_CACHE_BYTES).build() }
            .build()

    private companion object {
        const val IMAGE_MEMORY_CACHE_BYTES = 16L * 1024 * 1024
    }
}

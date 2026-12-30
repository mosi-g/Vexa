package dev.vexa.vpn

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
import dev.vexa.vpn.core.VpnManager
import dev.vexa.vpn.core.XrayController
import dev.vexa.vpn.core.platform.LocaleManager
import dev.vexa.vpn.data.settings.SettingsRepository
import dev.vexa.vpn.di.AppContainer

class VexaApp : Application(), SingletonImageLoader.Factory {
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
        dev.vexa.vpn.core.PlatformHttpGuard.install()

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

        // Modular cores: bind the store first (loads installed.json,
        // quarantines JNI cores whose crash marker survived).
        dev.vexa.vpn.core.store.CoreStore.init(this)

        container = AppContainer(this)

        // Xray is a child process started on connect/probe; only
        // remember the context here.
        XrayController.rememberContext(this)
        runCatching {
            getSystemService(android.app.NotificationManager::class.java)
                ?.cancel(dev.vexa.vpn.core.VpnNotifications.NOTIFICATION_ID)
        }
        runCatching { dev.vexa.vpn.core.Ikev2Controller.reconcileAtLaunch(this) }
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

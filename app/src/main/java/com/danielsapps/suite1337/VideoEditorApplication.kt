package com.danielsapps.suite1337

import android.app.Application
import android.content.ComponentCallbacks2
import androidx.lifecycle.ProcessLifecycleOwner
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import com.danielsapps.suite1337.core.di.AppContainer

class VideoEditorApplication : Application(), SingletonImageLoader.Factory {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        // Zero eager background work, ONNX initialization, Room reads, or network monitors on cold start.
        com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionCoordinator
            .installApplicationContext(this)
        container = AppContainer(this)
        // Weak foreground-activity tracking so installer confirmation intents launch from a visible Activity.
        com.danielsapps.suite1337.core.explorer.apk.ForegroundActivityTracker.install(this)
        ProcessLifecycleOwner.get().lifecycle.addObserver(container.visibilitySessionObserver)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::container.isInitialized) {
            container.onTrimMemory(level)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onLowMemory() {
        super.onLowMemory()
        if (::container.isInitialized) {
            container.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        }
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        return container.wideFormatImageLoader
    }
}

package com.intelligame.bank

import android.app.Activity
import android.app.Application
import android.os.Bundle
import java.lang.ref.WeakReference

class MfbApp : Application(), Application.ActivityLifecycleCallbacks {
    @Volatile private var resumedCount: Int = 0
    @Volatile private var current: WeakReference<Activity>? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        AppLog.install(this)
        registerActivityLifecycleCallbacks(this)
    }

    override fun onActivityResumed(activity: Activity) {
        resumedCount += 1
        current = WeakReference(activity)
    }

    override fun onActivityPaused(activity: Activity) {
        resumedCount = (resumedCount - 1).coerceAtLeast(0)
        val cur = current?.get()
        if (cur === activity) current = null
    }

    override fun onActivityDestroyed(activity: Activity) {
        val cur = current?.get()
        if (cur === activity) current = null
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityStarted(activity: Activity) {}
    override fun onActivityStopped(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}

    companion object {
        @Volatile var instance: MfbApp? = null
            private set

        fun isForeground(): Boolean = (instance?.resumedCount ?: 0) > 0

        fun foregroundActivity(): Activity? {
            val a = instance?.current?.get() ?: return null
            return if (!a.isFinishing && !a.isDestroyed) a else null
        }
    }
}

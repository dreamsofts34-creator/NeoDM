package com.dreamsofts.neodm.presence

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import com.dreamsofts.neodm.runtime.AwayEvaluator
import com.dreamsofts.neodm.runtime.PresenceProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * User presence (Phase 2.5, contracts §1.9): screen ON **and** the app
 * in the foreground. Framework APIs only — no new dependency
 * (`lifecycle-process` is not on the classpath): a context-registered
 * screen broadcast receiver plus `Application.ActivityLifecycleCallbacks`.
 *
 * The initial value is the live screen state (the safe default is
 * "present", never "unlimited": an app starting with the screen on is
 * about to be in the foreground, and the first activity callback
 * confirms it within milliseconds). The provider is app-scoped, so
 * there is nothing to unregister.
 */
@Singleton
class AppPresenceProvider @Inject constructor(
    @ApplicationContext context: Context,
) : PresenceProvider {

    private val appContext = context.applicationContext
    private val _isPresent = MutableStateFlow(true)
    override val isPresent: StateFlow<Boolean> = _isPresent

    @Volatile
    private var screenOn: Boolean = true

    @Volatile
    private var foregroundActivities: Int = 0

    /**
     * Phase 3.7 (T056, contracts §7.1): epoch ms of the last app
     * interaction (a resumed activity — the user is looking at the app
     * and can act). Away = screen OFF, or 1 minute without interaction
     * (the adopted proxy signal; the desktop input-inactivity signal is
     * not claimed to exist). A 10 s idle timer re-checks, so the flow
     * flips within ~10 s of the minute elapsing without any callback.
     */
    @Volatile
    private var lastInteractionMs: Long = System.currentTimeMillis()

    /** App-scoped timer (process lifetime — the provider is a @Singleton). */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON -> updatePresence(screenOn = true)
                Intent.ACTION_SCREEN_OFF -> updatePresence(screenOn = false)
            }
        }
    }

    private val activityCallbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) {
            updatePresence(foregroundDelta = +1)
        }
        override fun onActivityResumed(activity: Activity) {
            // An interaction: the user is looking at a live activity.
            lastInteractionMs = System.currentTimeMillis()
            updatePresence()
        }
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) {
            updatePresence(foregroundDelta = -1)
        }
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    init {
        val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        screenOn = powerManager?.isInteractive ?: true
        _isPresent.value = screenOn
        (appContext as Application).registerActivityLifecycleCallbacks(activityCallbacks)
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            appContext.registerReceiver(screenReceiver, filter)
        }
        // Phase 3.7 (T056): the idle timer — re-evaluates every 10 s so
        // the flow flips within ~10 s of a minute without interaction.
        scope.launch {
            while (true) {
                delay(10_000)
                updatePresence()
            }
        }
    }

    @Synchronized
    private fun updatePresence(screenOn: Boolean? = null, foregroundDelta: Int = 0) {
        if (screenOn != null) this.screenOn = screenOn
        foregroundActivities = (foregroundActivities + foregroundDelta).coerceAtLeast(0)
        _isPresent.value = !AwayEvaluator.isAway(
            screenOn = this.screenOn,
            foregroundActivities = foregroundActivities,
            lastInteractionMs = lastInteractionMs,
            nowMs = System.currentTimeMillis(),
        )
    }
}

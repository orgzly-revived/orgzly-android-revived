package com.orgzly.android.espresso.util

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.orgzly.android.ui.main.MainActivity
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

internal fun ActivityScenario<MainActivity>.setOrientationAndWait(requestedOrientation: Int) {
    val orientation = when (requestedOrientation) {
        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT -> Configuration.ORIENTATION_PORTRAIT
        ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE -> Configuration.ORIENTATION_LANDSCAPE
        else -> error("Unsupported test orientation: $requestedOrientation")
    }
    // Both onActivity and runOnMainSync can otherwise block the test thread past the deadline.
    val main = Handler(Looper.getMainLooper())
    val deadline = SystemClock.uptimeMillis() + 5000
    fun <T> onMain(action: () -> T): T {
        val task = FutureTask<T> { action() }
        main.post(task)
        try {
            return task.get(deadline - SystemClock.uptimeMillis(), TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            throw AssertionError("Main thread did not respond while changing orientation to $orientation", e)
        } finally {
            // Never interrupt the UI thread or leave a pending rotation for the next test.
            task.cancel(false)
            main.removeCallbacks(task)
        }
    }

    onMain { onActivity { it.requestedOrientation = requestedOrientation } }

    // The orientation request returns before Android recreates and lays out the activity.
    while (SystemClock.uptimeMillis() < deadline) {
        val ready = onMain {
            ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<MainActivity>()
                .any { activity ->
                    val decor = activity.window.decorView
                    val correctDimensions = if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
                        decor.width > decor.height
                    } else {
                        decor.height > decor.width
                    }
                    activity.resources.configuration.orientation == orientation &&
                            correctDimensions && decor.isLaidOut && !decor.isLayoutRequested
                }
        }
        if (ready) return
        SystemClock.sleep(50)
    }
    throw AssertionError("Activity did not finish changing orientation to $orientation")
}

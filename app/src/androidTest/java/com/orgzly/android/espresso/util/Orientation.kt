package com.orgzly.android.espresso.util

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.orgzly.android.ui.main.MainActivity

internal fun ActivityScenario<MainActivity>.setOrientationAndWait(requestedOrientation: Int) {
    val orientation = when (requestedOrientation) {
        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT -> Configuration.ORIENTATION_PORTRAIT
        ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE -> Configuration.ORIENTATION_LANDSCAPE
        else -> error("Unsupported test orientation: $requestedOrientation")
    }
    onActivity { activity ->
        activity.requestedOrientation = requestedOrientation
    }

    // The orientation request returns before Android recreates and lays out the activity.
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val deadline = SystemClock.uptimeMillis() + 5000
    while (SystemClock.uptimeMillis() < deadline) {
        var ready = false
        instrumentation.runOnMainSync {
            ready = ActivityLifecycleMonitorRegistry.getInstance()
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

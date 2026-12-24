package com.orgzly.android

import android.os.Looper
import android.util.Log
import org.junit.runner.Description
import org.junit.runner.Result
import org.junit.runner.notification.RunListener
import java.util.Timer
import java.util.TimerTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.schedule

/** Enabled by the CI runner. Capture both stacks even when the main thread is blocked. */
class StalledTestListener : RunListener() {
    private val timer = Timer("StalledTestListener", true)
    private var pending: TimerTask? = null

    override fun testStarted(description: Description) {
        val testThread = Thread.currentThread()
        pending = timer.schedule(TimeUnit.MINUTES.toMillis(2)) {
            Log.w(TAG, "Still running after two minutes: ${description.displayName}")
            dumpThread(testThread)
            dumpThread(Looper.getMainLooper().thread)
        }
    }

    override fun testFinished(description: Description) {
        pending?.cancel()
    }

    override fun testRunFinished(result: Result) {
        timer.cancel()
    }

    private fun dumpThread(thread: Thread) {
        Log.w(TAG, "${thread.name} (${thread.state})")
        for (frame in thread.stackTrace) {
            Log.w(TAG, "    at $frame")
        }
    }

    private companion object {
        const val TAG = "StalledTest"
    }
}

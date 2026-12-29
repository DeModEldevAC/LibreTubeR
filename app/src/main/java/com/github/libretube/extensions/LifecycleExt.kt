package com.github.libretube.extensions

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Calls [action] now and then every [intervalMs] milliseconds, but only while this lifecycle is
 * at least started. It pauses when the app goes to the background (instead of waking the device
 * up for updates that nobody can see) and resumes when it comes back. It ends for good when the
 * lifecycle is destroyed, so unlike a self-rescheduling [android.os.Handler] it can't keep running
 * or keep views alive after a screen is closed.
 */
fun LifecycleOwner.repeatWhileStarted(intervalMs: Long, action: () -> Unit): Job {
    return lifecycleScope.launch {
        repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                action()
                delay(intervalMs)
            }
        }
    }
}

package com.efira.app.modem

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * Number of maps on screen while the app is in the foreground. With Settings.locationAlways off, the modem requests
 * location fixes only while this is above 0 (ModemMonitor.places).
 */
object MapPresence {
    private val shown = MutableStateFlow(0)
    val count: StateFlow<Int> = shown

    internal fun add(delta: Int) = shown.update { (it + delta).coerceAtLeast(0) }
}

/** Counts a map in [MapPresence] while [shown] and the app is at least STARTED. */
@Composable
fun MapOnScreen(shown: Boolean) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(shown, lifecycle) {
        var counted = false
        fun count(on: Boolean) {
            if (on == counted) return
            counted = on
            MapPresence.add(if (on) 1 else -1)
        }
        val observer = LifecycleEventObserver { _, _ -> count(shown && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            count(false)
        }
    }
}

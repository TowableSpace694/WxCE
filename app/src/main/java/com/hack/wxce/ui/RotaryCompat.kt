package com.hack.wxce.ui

import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnState
import java.util.concurrent.atomic.AtomicInteger

object RotaryEventCompat {

    const val PIXELS_PER_STEP = 52f

    fun extractAxisValue(event: MotionEvent): Float {
        if (event.actionMasked != MotionEvent.ACTION_SCROLL) return 0f
        for (axis in intArrayOf(
            MotionEvent.AXIS_SCROLL,
            MotionEvent.AXIS_VSCROLL,
            MotionEvent.AXIS_HSCROLL,
        )) {
            val value = event.getAxisValue(axis)
            if (value.isFinite() && value != 0f) return value
        }
        return 0f
    }

    fun isRotarySource(event: MotionEvent): Boolean =
        (event.source and InputDevice.SOURCE_ROTARY_ENCODER) == InputDevice.SOURCE_ROTARY_ENCODER

    fun obtainStandardRotaryEvent(event: MotionEvent): MotionEvent? {
        val delta = extractAxisValue(event)
        if (delta == 0f) return null
        return runCatching {
            val props = MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_UNKNOWN
            }
            val coords = MotionEvent.PointerCoords().apply {
                setAxisValue(MotionEvent.AXIS_SCROLL, delta)
            }
            MotionEvent.obtain(
                event.downTime,
                event.eventTime,
                MotionEvent.ACTION_SCROLL,
                1,
                arrayOf(props),
                arrayOf(coords),
                event.metaState,
                event.buttonState,
                event.xPrecision,
                event.yPrecision,
                event.deviceId,
                event.edgeFlags,
                InputDevice.SOURCE_ROTARY_ENCODER,
                event.flags,
            )
        }.getOrNull()
    }
}

object RotaryHub {

    private const val TAG = "RotaryHub"

    private val listStack = mutableListOf<TransformingLazyColumnState>()
    private val interceptors = mutableListOf<(Float) -> Boolean>()
    private val dialogOpenCount = AtomicInteger(0)

    val isSuspended: Boolean
        get() = dialogOpenCount.get() > 0

    fun suspendDispatch() {
        dialogOpenCount.incrementAndGet()
    }

    fun resumeDispatch() {
        dialogOpenCount.updateAndGet { (it - 1).coerceAtLeast(0) }
    }

    fun attach(state: TransformingLazyColumnState) {
        synchronized(listStack) {
            listStack.remove(state)
            listStack.add(state)
        }
    }

    fun detach(state: TransformingLazyColumnState) {
        synchronized(listStack) {
            listStack.remove(state)
        }
    }

    val current: TransformingLazyColumnState?
        get() = synchronized(listStack) { listStack.lastOrNull() }

    fun pushInterceptor(handler: (Float) -> Boolean) {
        synchronized(interceptors) {
            interceptors.remove(handler)
            interceptors.add(handler)
        }
    }

    fun popInterceptor(handler: (Float) -> Boolean) {
        synchronized(interceptors) {
            interceptors.remove(handler)
        }
    }

    fun dispatch(delta: Float): Boolean {
        if (isSuspended || delta == 0f) return false

        val handler = synchronized(interceptors) { interceptors.lastOrNull() }
        if (handler != null) {
            val handled = runCatching { handler(delta) }
                .onFailure { Log.w(TAG, "interceptor error: ${it.message}") }
                .getOrDefault(false)
            if (handled) return true
        }

        val state = current ?: return false
        val consumed = runCatching { state.dispatchRawDelta(delta) }
            .onFailure { Log.w(TAG, "dispatchRawDelta error: ${it.message}") }
            .getOrDefault(0f)
        return consumed != 0f
    }
}

@Composable
fun RotaryDialogGuard(visible: Boolean) {
    DisposableEffect(visible) {
        if (visible) {
            RotaryHub.suspendDispatch()
            onDispose { RotaryHub.resumeDispatch() }
        } else {
            onDispose {}
        }
    }
}

@Composable
fun BindRotaryListState(state: TransformingLazyColumnState) {
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, state) {
        val lifecycle = lifecycleOwner.lifecycle
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            RotaryHub.attach(state)
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> RotaryHub.attach(state)
                Lifecycle.Event.ON_PAUSE -> RotaryHub.detach(state)
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            RotaryHub.detach(state)
        }
    }
}

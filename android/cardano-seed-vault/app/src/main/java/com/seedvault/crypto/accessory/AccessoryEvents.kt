package com.seedvault.crypto.accessory

import android.hardware.usb.UsbAccessory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Process-wide bridge between [com.seedvault.MainActivity] (which receives the
 * USB intents from the OS) and [com.seedvault.viewmodel.TransferViewModel]
 * (which acts on them).
 *
 * The activity is the only place that can receive `USB_ACCESSORY_ATTACHED` and
 * the system-wide `USB_ACCESSORY_DETACHED` broadcast, but it cannot synchronously
 * call into a ViewModel that may not have been created yet (cold-start case).
 * This object holds the latest event so the ViewModel can pick it up the moment
 * it starts collecting.
 *
 * Each event is consumed exactly once: the ViewModel sets [pendingAccessory]
 * back to `null` after acting on it, and the [detachTick] counter is read
 * monotonically by the ViewModel via `drop(1).collect`.
 */
internal object AccessoryEvents {
    /** Latest USB accessory waiting to be claimed. Cleared by the consumer. */
    private val _pendingAccessory = MutableStateFlow<UsbAccessory?>(null)
    val pendingAccessory: StateFlow<UsbAccessory?> = _pendingAccessory.asStateFlow()

    /**
     * Monotonically increasing counter; bumped each time a USB_ACCESSORY_DETACHED
     * broadcast is observed. Consumers `drop(1)` to skip the initial value and
     * react only to subsequent changes.
     */
    private val _detachTick = MutableStateFlow(0)
    val detachTick: StateFlow<Int> = _detachTick.asStateFlow()

    fun postAttached(accessory: UsbAccessory) {
        _pendingAccessory.value = accessory
    }

    fun consumeAttached() {
        _pendingAccessory.value = null
    }

    fun postDetached() {
        _detachTick.value = _detachTick.value + 1
    }
}

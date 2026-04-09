package com.seedvault.viewmodel

import android.app.Application
import android.hardware.usb.UsbAccessory
import androidx.test.core.app.ApplicationProvider
import com.seedvault.crypto.accessory.AccessoryEvents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Verifies the init-block contract that drove the cold-start provisioning bug:
 *
 * If a USB accessory was already buffered into [AccessoryEvents] before the
 * TransferViewModel started collecting (cold-start path: host script ran first,
 * MainActivity received USB_ACCESSORY_ATTACHED, the user later navigated to
 * the Transfer screen), the init-block must NOT consume the pending accessory
 * while the state is still IDLE. It must leave it pending so that
 * [TransferViewModel.setPassphrase] can pick it up after biometric +
 * passphrase entry.
 *
 * The previous version eagerly cleared pending in IDLE, which stranded the
 * user on the AWAITING_USB screen forever (and the host script timed out).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class TransferViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        // viewModelScope dispatches on Main; redirect Main to a controlled
        // scheduler so we can advance time deterministically.
        Dispatchers.setMain(testDispatcher)
        // Ensure no leftover state from another test in the same JVM.
        AccessoryEvents.consumeAttached()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        AccessoryEvents.consumeAttached()
    }

    private fun newViewModel(): TransferViewModel {
        val app = ApplicationProvider.getApplicationContext<Application>()
        return TransferViewModel(app)
    }

    /**
     * UsbAccessory is a final class with a hidden constructor. Robolectric
     * loads the real Android class, and reflection bypasses the @SystemApi
     * compile-time visibility restriction.
     */
    private fun fakeAccessory(serial: String = "TEST-SERIAL"): UsbAccessory {
        val ctor = UsbAccessory::class.java.getDeclaredConstructor(
            String::class.java, // manufacturer
            String::class.java, // model
            String::class.java, // description
            String::class.java, // version
            String::class.java, // uri
            String::class.java, // serial
        )
        ctor.isAccessible = true
        return ctor.newInstance(
            "CardanoHsm",
            "SeedVault",
            "test accessory",
            "1.0",
            "https://test",
            serial,
        )
    }

    @Test
    fun `pending accessory posted before VM creation is NOT consumed in IDLE`() = runTest(testDispatcher) {
        // Cold-start ordering: MainActivity buffered the accessory, the
        // ViewModel is created later when the user navigates to Transfer.
        AccessoryEvents.postAttached(fakeAccessory())
        assertNotNull(
            "precondition: accessory should be posted",
            AccessoryEvents.pendingAccessory.value,
        )

        val vm = newViewModel()
        // Let the init-block collector run.
        advanceUntilIdle()

        // The bug: previous code consumed the pending accessory here even
        // though state was IDLE, leaving setPassphrase nothing to attach to.
        assertNotNull(
            "init block must NOT consume pending accessory while in IDLE",
            AccessoryEvents.pendingAccessory.value,
        )
        assertEquals(TransferState.IDLE, vm.state.value)
    }

    @Test
    fun `pending accessory posted after VM creation is NOT consumed in IDLE`() = runTest(testDispatcher) {
        // Hot-plug ordering: ViewModel exists, then USB attaches.
        val vm = newViewModel()
        advanceUntilIdle()

        AccessoryEvents.postAttached(fakeAccessory())
        advanceUntilIdle()

        assertNotNull(
            "init block must NOT consume pending accessory while in IDLE",
            AccessoryEvents.pendingAccessory.value,
        )
        assertEquals(TransferState.IDLE, vm.state.value)
    }

    @Test
    fun `null pendingAccessory does not crash the init block`() = runTest(testDispatcher) {
        // Default state — pendingAccessory.value is null on a fresh process.
        // The collector must handle the null case (acc != null short-circuits).
        val vm = newViewModel()
        advanceUntilIdle()

        assertNull(AccessoryEvents.pendingAccessory.value)
        assertEquals(TransferState.IDLE, vm.state.value)
    }

    @Test
    fun `setPassphrase without prior biometric goes to ERROR`() = runTest(testDispatcher) {
        // Defensive check: setPassphrase should only run after a successful
        // biometric decrypt populated decryptedMnemonic. Calling it cold
        // must produce an ERROR rather than NPEing or silently advancing.
        val vm = newViewModel()
        advanceUntilIdle()

        vm.setPassphrase("anything")
        advanceUntilIdle()

        assertEquals(TransferState.ERROR, vm.state.value)
    }

    @Test
    fun `cancel resets state but PRESERVES the pending accessory`() = runTest(testDispatcher) {
        // Regression for the auto-nav cancel-eats-pending bug. The auto-nav
        // LaunchedEffect calls transferViewModel.cancel() before navigating
        // from Home → Transfer to clean up any stale state from a previous
        // attempt. If cancel() also consumed the pending accessory, the very
        // accessory the user is trying to use would be eaten before
        // setPassphrase() ever runs, and they'd be stranded on AWAITING_USB.
        val vm = newViewModel()
        advanceUntilIdle()
        AccessoryEvents.postAttached(fakeAccessory())
        advanceUntilIdle()

        // Pending is still set (init block must not have consumed it).
        assertNotNull(AccessoryEvents.pendingAccessory.value)

        vm.cancel()
        advanceUntilIdle()

        // cancel() resets the ViewModel's transfer-related state but does
        // NOT touch the pending accessory. The accessory represents an
        // unused USB consent grant from the OS; the only legitimate paths
        // that consume it are successful attachment (rememberAccessory /
        // setPassphrase) and an OS detach event.
        assertNotNull(
            "cancel() must NOT consume the pending accessory — auto-nav path depends on it",
            AccessoryEvents.pendingAccessory.value,
        )
        assertEquals(TransferState.IDLE, vm.state.value)
    }

    @Test
    fun `auto-nav cancel-then-setPassphrase still attaches the pending accessory`() = runTest(testDispatcher) {
        // Full end-to-end of the cold-start path on the ViewModel side:
        //   1. accessory posted (host script ran first)
        //   2. auto-nav cancel() (NavGraph onBeforeNavigate)
        //   3. user authenticates + enters passphrase
        //   4. setPassphrase() must find the still-pending accessory and
        //      transition to SERVING (or, in this test, at least find a
        //      non-null pendingAccessory.value to act on).
        val vm = newViewModel()
        advanceUntilIdle()
        AccessoryEvents.postAttached(fakeAccessory())
        advanceUntilIdle()

        // Step 2: auto-nav fires its onBeforeNavigate.
        vm.cancel()
        advanceUntilIdle()

        // Pending must still be there for step 4 to succeed.
        assertNotNull(
            "after auto-nav cancel(), pending accessory must remain so setPassphrase can attach",
            AccessoryEvents.pendingAccessory.value,
        )
    }
}

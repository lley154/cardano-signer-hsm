package com.seedvault

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.fragment.app.FragmentActivity
import com.seedvault.crypto.accessory.AccessoryEvents
import com.seedvault.navigation.NavGraph
import com.seedvault.ui.theme.SeedVaultTheme

class MainActivity : FragmentActivity() {

    private val detachReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == UsbManager.ACTION_USB_ACCESSORY_DETACHED) {
                AccessoryEvents.postDetached()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // FLAG_SECURE blocks screenshots, screen recordings, and capture by
        // accessibility-style screen-reader apps for *every* screen in the app.
        // The mnemonic, the confirmation taps, the passphrase entry, and the
        // bearer token are all sensitive — guarding them at the activity level
        // is simpler and harder to forget than per-screen flags.
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE,
        )
        enableEdgeToEdge()

        // Listen for the system-wide detach broadcast. NOT_EXPORTED so we
        // can't be spoofed by other apps with a fake intent.
        val detachFilter = IntentFilter(UsbManager.ACTION_USB_ACCESSORY_DETACHED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(detachReceiver, detachFilter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(detachReceiver, detachFilter)
        }

        // Cold-start: the OS launched us with USB_ACCESSORY_ATTACHED in the
        // launch Intent because the user just plugged in the cable + tapped
        // Allow on the consent dialog. Buffer the accessory so the
        // TransferViewModel can pick it up after biometric + passphrase.
        handleAccessoryIntent(intent)

        setContent {
            SeedVaultTheme {
                NavGraph()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Hot-plug: the activity was already running and the user just
        // plugged in / approved the consent dialog.
        handleAccessoryIntent(intent)
    }

    private fun handleAccessoryIntent(intent: Intent?) {
        if (intent?.action != UsbManager.ACTION_USB_ACCESSORY_ATTACHED) return

        val accessory: UsbAccessory? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY)
            }
        if (accessory != null) {
            AccessoryEvents.postAttached(accessory)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(detachReceiver)
        } catch (_: Exception) {
            // already unregistered
        }
    }
}

package com.seedvault.crypto.accessory

import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.os.ParcelFileDescriptor
import android.util.Log
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Size of the buffer we wrap around the AOA FileInputStream. MUST be at least
 * as large as Android's `f_accessory` driver's BULK_BUFFER_SIZE (16 KiB on
 * every kernel that ships AOA), and ideally a bit larger.
 *
 * Why this matters: `f_accessory.acc_read()` does
 *
 *     xfer = min(req->actual, count); copy_to_user(...); requeue_req;
 *
 * — i.e. if userspace asks for fewer bytes than the URB actually contains, the
 * leftover bytes are silently DROPPED when the URB is requeued. A naive
 * `FileInputStream.read()` (the no-arg, single-byte form) hits this every time
 * and loses the rest of whatever bulk packet just landed. Wrapping the FD in
 * a `BufferedInputStream` with a buffer ≥ BULK_BUFFER_SIZE makes the
 * underlying read pull a full URB's worth in one syscall, then serves it to
 * the framing layer in whatever-sized chunks the framing layer asks for.
 */
private const val ACCESSORY_READ_BUFFER_SIZE: Int = 16 * 1024

private const val TAG = "SeedVault"

/**
 * One-shot seed delivery over a USB Open Accessory connection.
 *
 * The OS routes accessory connections to this app via the system consent
 * dialog (matching `accessory_filter.xml`). By the time `attach()` is called,
 * the user has tapped Allow on that dialog AND on the biometric prompt.
 *
 * The class owns:
 *   - the (already-decrypted) mnemonic CharArray and passphrase
 *   - the [ParcelFileDescriptor] for the accessory's bulk endpoints
 *   - a daemon I/O thread running [runLoop]
 *
 * After serving the seed (or on any error), the mnemonic is zeroized in
 * place and the file descriptor is closed.
 */
class AccessoryServer(
    private val mnemonic: CharArray,
    private val passphrase: String,
    private val onComplete: (success: Boolean, message: String) -> Unit,
) {
    private val served = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private var thread: Thread? = null
    private var fd: ParcelFileDescriptor? = null

    /**
     * Open the accessory file descriptor and start the I/O loop on a daemon
     * thread. Returns immediately. Completion is delivered via [onComplete].
     */
    fun attach(usbManager: UsbManager, accessory: UsbAccessory) {
        Log.i(TAG, "AccessoryServer.attach: calling openAccessory…")
        val openedFd: ParcelFileDescriptor? = try {
            usbManager.openAccessory(accessory)
        } catch (e: SecurityException) {
            Log.e(TAG, "openAccessory: SecurityException", e)
            zeroize()
            onComplete(false, "USB accessory permission denied: ${e.message}")
            return
        } catch (e: Exception) {
            Log.e(TAG, "openAccessory: unexpected exception", e)
            zeroize()
            onComplete(false, "Failed to open USB accessory: ${e.message}")
            return
        }
        if (openedFd == null) {
            Log.e(TAG, "openAccessory returned null — no permission, or device gone")
            zeroize()
            onComplete(false, "USB accessory unavailable (cable unplugged?)")
            return
        }
        Log.i(TAG, "openAccessory returned a valid FD; starting I/O thread")
        fd = openedFd

        thread = Thread {
            Log.i(TAG, "AccessoryServer-IO thread started")
            // BufferedInputStream is required, not optional. See the comment
            // on ACCESSORY_READ_BUFFER_SIZE — `f_accessory.acc_read()` drops
            // any URB bytes the userspace caller doesn't consume, so the
            // underlying read MUST be one large bulk pull. The framing layer
            // then reads from the in-memory buffer.
            val input: InputStream = BufferedInputStream(
                FileInputStream(openedFd.fileDescriptor),
                ACCESSORY_READ_BUFFER_SIZE,
            )
            val output = FileOutputStream(openedFd.fileDescriptor)
            try {
                runLoop(input, output)
                Log.i(TAG, "runLoop returned cleanly")
            } catch (e: IOException) {
                Log.e(TAG, "runLoop threw IOException", e)
                if (!closed.get()) {
                    onComplete(false, "USB I/O error: ${e.message}")
                }
            } finally {
                Log.i(TAG, "AccessoryServer-IO thread cleanup")
                cleanup()
            }
        }.apply {
            name = "AccessoryServer-IO"
            isDaemon = true
            start()
        }
    }

    /**
     * Read frames in a loop and dispatch by `type` field. Visible for testing
     * with [java.io.ByteArrayInputStream] / [java.io.ByteArrayOutputStream].
     *
     * Behavior:
     *   - `hello`     → `{"type":"ack"}`, then keep looping
     *   - `get_seed`  → first call returns the seed and exits the loop;
     *                   subsequent calls return `error/already_served`.
     *   - anything else → `error/bad_request`
     *   - clean EOF (peer closed) → exit the loop without an error
     */
    internal fun runLoop(input: InputStream, output: OutputStream) {
        Log.i(TAG, "runLoop: entering frame loop, blocking on first read…")
        while (!closed.get()) {
            val raw = Framing.readFrame(input) ?: run {
                Log.i(TAG, "runLoop: clean EOF on read — peer closed")
                return
            }
            Log.i(TAG, "runLoop: received frame (${raw.length} bytes)")

            val type: String = try {
                JSONObject(raw).optString("type", "")
            } catch (_: Exception) {
                Log.w(TAG, "runLoop: frame is not JSON, replying bad_request")
                Framing.writeFrame(output, errorJson("bad_request", "frame is not JSON"))
                continue
            }

            Log.i(TAG, "runLoop: dispatching type=$type")
            when (type) {
                "hello" -> {
                    Framing.writeFrame(output, """{"type":"ack"}""")
                    Log.i(TAG, "runLoop: replied ack to hello")
                }
                "get_seed" -> {
                    if (!served.compareAndSet(false, true)) {
                        Log.w(TAG, "runLoop: get_seed replay, replying already_served")
                        Framing.writeFrame(
                            output,
                            errorJson("already_served", "seed already delivered"),
                        )
                        return
                    }
                    Log.i(TAG, "runLoop: writing seed frame")
                    Framing.writeFrame(output, buildSeedJson())
                    Log.i(TAG, "runLoop: seed frame written, calling onComplete(true)")
                    onComplete(true, "Seed delivered successfully")
                    return
                }
                else -> {
                    Log.w(TAG, "runLoop: unknown type=$type, replying bad_request")
                    Framing.writeFrame(
                        output,
                        errorJson("bad_request", "unknown type: $type"),
                    )
                }
            }
        }
        Log.i(TAG, "runLoop: closed flag set, exiting loop")
    }

    /** Tear down the connection and zeroize secrets. Idempotent. */
    fun close() {
        if (!closed.compareAndSet(false, true)) return
        cleanup()
    }

    private fun cleanup() {
        zeroize()
        try {
            fd?.close()
        } catch (_: Exception) {
            // best-effort
        }
        fd = null
    }

    private fun zeroize() {
        mnemonic.fill('\u0000')
    }

    /**
     * Build the seed-response JSON. We hand-build the string instead of using
     * `JSONObject.toString()` so we don't allocate an intermediate `HashMap`
     * holding another copy of the mnemonic. (The mnemonic still ends up
     * in an immutable [String] inside the framing layer — Java strings can't
     * be zeroized — but at least we avoid an extra hop.)
     */
    private fun buildSeedJson(): String {
        val mnemonicStr = String(mnemonic)
        val sb = StringBuilder()
        sb.append("""{"type":"seed","mnemonic":"""")
        sb.append(escapeJson(mnemonicStr))
        sb.append("""","passphrase":"""")
        sb.append(escapeJson(passphrase))
        sb.append(""""}""")
        return sb.toString()
    }

    private fun escapeJson(s: String): String {
        if (s.isEmpty()) return s
        val sb = StringBuilder(s.length + 8)
        for (ch in s) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun errorJson(code: String, message: String): String {
        return """{"type":"error","code":"${escapeJson(code)}","message":"${escapeJson(message)}"}"""
    }
}

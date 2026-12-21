@file:Suppress("DEPRECATION")

package com.btbridge.app

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.Camera
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import com.btbridge.app.core.Log
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.concurrent.Executors

/**
 * The camera picture, looking for a QR code. Uses Android's first camera interface: it is the only one that exists on
 * every version this app runs on. [onText] and [onFail] run on the main thread; [onText] returns true to stop looking.
 */
@SuppressLint("ViewConstructor")
class QrScanView(ctx: Context, private val onText: (String) -> Boolean, private val onFail: () -> Unit) : SurfaceView(ctx), SurfaceHolder.Callback {
    private var camera: Camera? = null
    private val decoder = Executors.newSingleThreadExecutor { r -> Thread(r, "qr").apply { isDaemon = true } }

    init { holder.addCallback(this) }

    override fun surfaceCreated(h: SurfaceHolder) {
        try {
            // open() finds only a back camera; a device with just a front one has it as number 0.
            val index = (0 until Camera.getNumberOfCameras()).firstOrNull { info(it).facing == Camera.CameraInfo.CAMERA_FACING_BACK } ?: 0
            val c = Camera.open(index)
            camera = c
            val p = c.parameters
            // Enough detail for the code, and small enough to read quickly on a weak phone.
            p.supportedPreviewSizes.filter { it.width in 640..1280 }
                .minByOrNull { kotlin.math.abs(it.width * 3 - it.height * 4) * 10 + kotlin.math.abs(it.width - 960) }
                ?.let { p.setPreviewSize(it.width, it.height) }
            val focus = p.supportedFocusModes.orEmpty()
            when {
                Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE in focus -> p.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
                Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO in focus -> p.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO
                Camera.Parameters.FOCUS_MODE_MACRO in focus -> p.focusMode = Camera.Parameters.FOCUS_MODE_MACRO
            }
            c.parameters = p
            c.setDisplayOrientation(rotation(index))
            c.setPreviewDisplay(h)
            c.startPreview()
            look()
        } catch (e: Exception) {
            Log.w("camera: $e")
            release()
            post { onFail() }
        }
    }

    override fun surfaceChanged(h: SurfaceHolder, format: Int, width: Int, height: Int) {}

    /** Also when the app goes to the background; the camera opens again with the next surface. */
    override fun surfaceDestroyed(h: SurfaceHolder) = release()

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        release()
        decoder.shutdown()
    }

    private fun release() {
        val c = camera ?: return
        camera = null
        runCatching { c.setOneShotPreviewCallback(null) }
        runCatching { c.stopPreview() }
        runCatching { c.release() }
    }

    /** Takes one picture, reads it on the side, and takes the next only when that is done. */
    private fun look() {
        val c = camera ?: return
        c.setOneShotPreviewCallback { data, _ ->
            val size = camera?.parameters?.previewSize ?: return@setOneShotPreviewCallback
            runCatching {
                decoder.execute {
                    val text = decode(data, size.width, size.height)
                    post { if (camera != null && (text == null || !onText(text))) look() }
                }
            }
        }
    }

    private fun decode(yuv: ByteArray, w: Int, h: Int): String? = try {
        // The reader finds the code at any angle, so the picture doesn't have to be turned.
        QRCodeReader().decode(BinaryBitmap(HybridBinarizer(PlanarYUVLuminanceSource(yuv, w, h, 0, 0, w, h, false)))).text
    } catch (_: Exception) { null }

    private fun info(i: Int) = Camera.CameraInfo().also { Camera.getCameraInfo(i, it) }

    /** How much to turn the picture so it looks upright on the screen (the formula from Android's documentation). */
    private fun rotation(index: Int): Int {
        val screen = when ((context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        val i = info(index)
        return if (i.facing == Camera.CameraInfo.CAMERA_FACING_FRONT) (360 - (i.orientation + screen) % 360) % 360
            else (i.orientation - screen + 360) % 360
    }
}

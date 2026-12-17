package app.george.phone

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Size
import android.view.Surface
import android.view.TextureView
import android.view.View
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.concurrent.Executor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The back camera, read for QR codes on the phone itself. No picture is kept, and none leaves
 * this class: only the words a code holds.
 */
@SuppressLint("ViewConstructor")
class Scanner(context: Context, private val found: (String) -> Unit, private val failed: () -> Unit) : TextureView(context), TextureView.SurfaceTextureListener {
    private val cameras = context.getSystemService(CameraManager::class.java)
    private var thread: HandlerThread? = null
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var request: CaptureRequest.Builder? = null
    private var reader: ImageReader? = null
    private var surface: Surface? = null
    private var size = Size(1280, 720)
    private var turned = 90
    private var opening = false

    /** Whether there's a light to switch on. */
    var hasLight = false
        private set

    init {
        surfaceTextureListener = this
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) = open()
    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = fit()
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {}
    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        close()
        return true
    }

    @SuppressLint("MissingPermission")
    fun open() {
        if (!isAvailable || opening || camera != null) return
        opening = true
        try {
            val all = cameras.cameraIdList
            val id = all.firstOrNull { cameras.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK } ?: all.firstOrNull() ?: return failed()
            val about = cameras.getCameraCharacteristics(id)
            hasLight = about.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            turned = about.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            // Enough to read a code across a desk, and no more to go through than that.
            size = about.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(ImageFormat.YUV_420_888).orEmpty()
                .filter { it.width <= 1920 && it.height <= 1440 }.minByOrNull { kotlin.math.abs(it.width * it.height - 1280 * 960) } ?: size
            val fresh = HandlerThread("george-eyes").also { it.start() }
            thread = fresh
            val handler = Handler(fresh.looper)
            fit()
            cameras.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    post { if (thread === fresh) look(device, handler) else device.close() }
                }

                override fun onDisconnected(device: CameraDevice) = lost(device)
                override fun onError(device: CameraDevice, code: Int) = lost(device)

                private fun lost(device: CameraDevice) {
                    device.close()
                    post {
                        if (thread !== fresh) return@post
                        close()
                        failed()
                    }
                }
            }, handler)
        } catch (_: CameraAccessException) {
            close()
            failed()
        } catch (_: SecurityException) {
            close()
            failed()
        }
    }

    private fun look(device: CameraDevice, handler: Handler) {
        camera = device
        val texture = surfaceTexture ?: return close()
        texture.setDefaultBufferSize(size.width, size.height)
        val seen = Surface(texture).also { surface = it }
        val eyes = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 2).also { reader = it }
        eyes.setOnImageAvailableListener(Reading(), handler)
        try {
            val asked = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(seen)
                addTarget(eyes.surface)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            }
            request = asked
            val here = Executor(handler::post)
            device.createCaptureSession(
                SessionConfiguration(
                    SessionConfiguration.SESSION_REGULAR, listOf(OutputConfiguration(seen), OutputConfiguration(eyes.surface)), here,
                    object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(ready: CameraCaptureSession) {
                            post {
                                if (camera !== device) return@post
                                session = ready
                                again()
                            }
                        }

                        override fun onConfigureFailed(session: CameraCaptureSession) {
                            post {
                                close()
                                failed()
                            }
                        }
                    },
                ),
            )
        } catch (_: CameraAccessException) {
            close()
            failed()
        }
    }

    private fun again() {
        val asked = request ?: return
        try {
            session?.setRepeatingRequest(asked.build(), null, null)
        } catch (_: CameraAccessException) {
        } catch (_: IllegalStateException) {
        }
    }

    fun light(on: Boolean) {
        request?.set(CaptureRequest.FLASH_MODE, if (on) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
        again()
    }

    private inner class Reading : ImageReader.OnImageAvailableListener {
        private val codes = QRCodeReader()
        private var bytes = ByteArray(0)
        private var last = ""
        private var lastAt = 0L
        private var count = 0

        override fun onImageAvailable(from: ImageReader) {
            val image = try {
                from.acquireLatestImage()
            } catch (_: IllegalStateException) {
                null
            } ?: return
            val words = image.use {
                // Its brightness is all that a code is made of.
                val plane = it.planes[0]
                val long = plane.rowStride * (it.height - 1) + it.width
                if (bytes.size != plane.rowStride * it.height) bytes = ByteArray(plane.rowStride * it.height)
                plane.buffer.get(bytes, 0, min(long, plane.buffer.remaining()))
                read(PlanarYUVLuminanceSource(bytes, plane.rowStride, it.height, 0, 0, it.width, it.height, false))
            } ?: return
            // The same one stays in sight for many pictures.
            val now = SystemClock.uptimeMillis()
            if (words == last && now - lastAt < 2_500) return
            last = words
            lastAt = now
            post { if (camera != null) found(words) }
        }

        private fun read(source: PlanarYUVLuminanceSource): String? = try {
            // A harder look every third time: it takes longer.
            val hints = if (count++ % 3 == 0) mapOf(DecodeHintType.TRY_HARDER to true) else emptyMap()
            codes.decode(BinaryBitmap(HybridBinarizer(source)), hints).text
        } catch (_: ReaderException) {
            null
        } finally {
            codes.reset()
        }
    }

    /** Fills the view with the picture, the right way up. */
    private fun fit() {
        val (vw, vh) = width.toFloat() to height.toFloat()
        if (vw == 0f || vh == 0f) return
        val rotation = display?.rotation ?: Surface.ROTATION_0
        val upright = (turned % 180 == 90) == (rotation % 2 == 0)
        // How wide and tall the picture is as it should be seen.
        val (pw, ph) = if (upright) size.height.toFloat() to size.width.toFloat() else size.width.toFloat() to size.height.toFloat()
        val fill = max(vw / pw, vh / ph)
        val matrix = Matrix()
        if (rotation % 2 == 1) {
            // The texture is laid out for the phone upright: undo that, and turn it.
            val from = RectF(0f, 0f, vw, vh)
            val to = RectF(0f, 0f, size.height.toFloat(), size.width.toFloat())
            to.offset(from.centerX() - to.centerX(), from.centerY() - to.centerY())
            matrix.setRectToRect(from, to, Matrix.ScaleToFit.FILL)
            matrix.postScale(fill, fill, vw / 2, vh / 2)
            matrix.postRotate(90f * (rotation - 2), vw / 2, vh / 2)
        } else {
            matrix.setScale(pw * fill / vw, ph * fill / vh, vw / 2, vh / 2)
            if (rotation == Surface.ROTATION_180) matrix.postRotate(180f, vw / 2, vh / 2)
        }
        setTransform(matrix)
    }

    fun close() {
        opening = false
        session?.close()
        session = null
        camera?.close()
        camera = null
        reader?.close()
        reader = null
        surface?.release()
        surface = null
        request = null
        thread?.quitSafely()
        thread = null
    }
}

/** Dark all around, and a window to hold the code in. */
@SuppressLint("ViewConstructor")
class Viewfinder(context: Context) : View(context) {
    private val ui = Ui(context)
    private val dark = Paint().apply { color = 0xB3000000.toInt() }
    private val corner = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xffffffff.toInt()
        style = Paint.Style.STROKE
        strokeWidth = ui.dp(4).toFloat()
        strokeCap = Paint.Cap.ROUND
    }
    private val around = Path()
    private val hole = Path()
    private val corners = Path()
    private var foundAt = 0L
    private val began = SystemClock.uptimeMillis()

    /** In the view's own points, for whoever puts words around it. */
    val window = RectF()

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val side = min(min(w, h) * 0.68f, ui.dp(300).toFloat())
        // A little above the middle, with the words under it.
        val middle = if (h > w) h * 0.44f else h * 0.46f
        window.set((w - side) / 2, middle - side / 2, (w + side) / 2, middle + side / 2)
    }

    /** The corners close in on the code. */
    fun found() {
        foundAt = SystemClock.uptimeMillis()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val t = (SystemClock.uptimeMillis() - began) / 1000f
        val moves = movingAllowed()
        val breath = if (moves && foundAt == 0L) ui.dp(3) * sin(t * 2.6f) else 0f
        val closing = if (foundAt == 0L) 0f else if (moves) ((SystemClock.uptimeMillis() - foundAt) / 220f).coerceAtMost(1f) else 1f
        val inset = breath + closing * window.width() * 0.07f
        val (l, top, r, b) = floatArrayOf(window.left + inset, window.top + inset, window.right - inset, window.bottom - inset)
        val round = ui.dp(34).toFloat()
        around.rewind()
        around.addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
        hole.rewind()
        hole.addRoundRect(l, top, r, b, round, round, Path.Direction.CW)
        around.op(hole, Path.Op.DIFFERENCE)
        canvas.drawPath(around, dark)
        val arm = ui.dp(18).toFloat()
        corners.rewind()
        for ((x, y, dx, dy) in listOf(floatArrayOf(l, top, 1f, 1f), floatArrayOf(r, top, -1f, 1f), floatArrayOf(r, b, -1f, -1f), floatArrayOf(l, b, 1f, -1f))) {
            corners.moveTo(x, y + dy * (round + arm))
            corners.lineTo(x, y + dy * round)
            // The same curve as the window's.
            corners.cubicTo(x, y + dy * round * 0.448f, x + dx * round * 0.448f, y, x + dx * round, y)
            corners.lineTo(x + dx * (round + arm), y)
        }
        canvas.drawPath(corners, corner)
        if (moves) postInvalidateOnAnimation()
    }
}

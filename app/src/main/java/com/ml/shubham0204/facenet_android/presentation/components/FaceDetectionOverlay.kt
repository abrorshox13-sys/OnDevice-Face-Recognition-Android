package com.ml.shubham0204.facenet_android.presentation.components

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.camera.core.AspectRatio
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import androidx.core.graphics.toRectF
import androidx.core.view.doOnLayout
import androidx.lifecycle.LifecycleOwner
import com.ml.shubham0204.facenet_android.DoorConfig
import com.ml.shubham0204.facenet_android.presentation.screens.detect_screen.DetectScreenViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

@SuppressLint("ViewConstructor")
@ExperimentalGetImage
class FaceDetectionOverlay(
    private val lifecycleOwner: LifecycleOwner,
    private val context: Context,
    private val viewModel: DetectScreenViewModel,
) : FrameLayout(context) {
    private val flatSearch: Boolean = true
    private var overlayWidth: Int = 0
    private var overlayHeight: Int = 0

    private var imageTransform: Matrix = Matrix()
    private var boundingBoxTransform: Matrix = Matrix()
    private var isImageTransformedInitialized = false
    private var isBoundingBoxTransformedInitialized = false

    private lateinit var frameBitmap: Bitmap

    @Volatile
    private var isProcessing = false
    private var cameraFacing: Int? = null
    private lateinit var boundingBoxOverlay: BoundingBoxOverlay
    private lateinit var previewView: PreviewView
    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    private var lastAnalyzedTime: Long = 0L
    private var lastDoorOpenTime: Long = 0L
    private var lastStrangerSaveTime: Long = 0L
    private var lastFaceSeenTime: Long = System.currentTimeMillis()
    private var lastCandidateName: String = ""
    private var consecutiveMatchCount: Int = 0
    private var currentBrightState: Boolean? = null

    companion object {
        private const val FRAME_INTERVAL_MS = 350L
        private const val DOOR_COOLDOWN_MS = 10_000L
        private const val STRANGER_COOLDOWN_MS = 15_000L
        private const val IDLE_DIM_DELAY_MS = 8_000L
        private const val MIN_AUTH_FACE_RATIO = 0.14f
        private const val MIN_STRANGER_FACE_RATIO = 0.10f
    }

    var predictions: Array<Prediction> = arrayOf()

    init {
        DoorConfig.syncRuntimeFlags(context)
        doOnLayout {
            overlayHeight = it.measuredHeight
            overlayWidth = it.measuredWidth
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        try {
            analysisExecutor.shutdown()
            val window = findActivity(context)?.window
            if (window != null) {
                val lp = window.attributes
                lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                window.attributes = lp
            }
        } catch (_: Exception) {}
    }

    private fun findActivity(ctx: Context): Activity? {
        var c = ctx
        while (c is ContextWrapper) {
            if (c is Activity) return c
            c = c.baseContext
        }
        return null
    }

    private fun updateScreenBrightness(bright: Boolean) {
        try {
            val enabled = DoorConfig.isNightBrightnessEnabled(context) && !DoorConfig.isSettingsOpen
            val desiredState: Boolean? = if (enabled) bright else null
            if (currentBrightState == desiredState) return
            currentBrightState = desiredState

            post {
                try {
                    val window = findActivity(context)?.window ?: return@post
                    val lp = window.attributes
                    lp.screenBrightness = when (desiredState) {
                        true -> 1.0f
                        false -> 0.05f
                        null -> WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                    }
                    window.attributes = lp
                } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
    }

    fun initializeCamera(cameraFacing: Int) {
        if (this.cameraFacing == cameraFacing && childCount == 2) {
            return
        }
        this.cameraFacing = cameraFacing
        this.isImageTransformedInitialized = false
        this.isBoundingBoxTransformedInitialized = false

        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        val previewView = PreviewView(context)
        val executor = ContextCompat.getMainExecutor(context)
        cameraProviderFuture.addListener(
            {
                try {
                    val cameraProvider = cameraProviderFuture.get()
                    val preview =
                        Preview.Builder().build().also {
                            it.setSurfaceProvider(previewView.surfaceProvider)
                        }
                    val cameraSelector =
                        CameraSelector.Builder().requireLensFacing(cameraFacing).build()
                    val frameAnalyzer =
                        ImageAnalysis
                            .Builder()
                            .setTargetAspectRatio(AspectRatio.RATIO_16_9)
                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                            .build()
                    frameAnalyzer.setAnalyzer(analysisExecutor, analyzer)
                    cameraProvider.unbindAll()
                    cameraProvider.bindToLifecycle(
                        lifecycleOwner,
                        cameraSelector,
                        preview,
                        frameAnalyzer,
                    )
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            },
            executor,
        )
        if (childCount == 2) {
            removeView(this.previewView)
            removeView(this.boundingBoxOverlay)
        }
        this.previewView = previewView
        addView(this.previewView)

        val boundingBoxOverlayParams =
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        this.boundingBoxOverlay = BoundingBoxOverlay(context)
        this.boundingBoxOverlay.setWillNotDraw(false)
        this.boundingBoxOverlay.setZOrderOnTop(true)
        addView(this.boundingBoxOverlay, boundingBoxOverlayParams)
    }

    private fun savePhotoToGallery(bitmap: Bitmap, fileName: String) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val contentValues = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Eshik_Begonalar")
                }
                val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues)
                uri?.let {
                    context.contentResolver.openOutputStream(it)?.use { out ->
                        bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
                    }
                }
            } else {
                val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "Eshik_Begonalar")
                if (!dir.exists()) dir.mkdirs()
                val file = File(dir, fileName)
                FileOutputStream(file).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun triggerDoorOpen(personName: String, percent: Int, rawBitmap: Bitmap) {
        val timeText = SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.getDefault()).format(Date())
        val isLockedDown = DoorConfig.isLockdownEnabled(context)

        if (isLockedDown) {
            DoorConfig.addLog(context, "🛑 BLOK: $personName ($percent%) — eshik ochilmadi")
            post {
                try {
                    Toast.makeText(context, "Tungi blok yoqilgan! Eshik ochilmadi.", Toast.LENGTH_SHORT).show()
                } catch (_: Exception) {}
            }
            CoroutineScope(Dispatchers.IO).launch {
                val stamped = DoorConfig.stampPhoto(rawBitmap, "$timeText | $personName | $percent% | BLOK", "#FF9800")
                val (ok, msg) = DoorConfig.sendTelegramPhotoWithStatus(
                    context,
                    stamped,
                    "🛑 Tungi blok paytida $personName keldi (eshik ochilmadi)!\n🎯 O'xshashlik: $percent%\n🕒 Vaqt: $timeText",
                )
                if (!ok) DoorConfig.addLog(context, "❌ TG xato: $msg")
            }
            return
        }

        DoorConfig.addLog(context, "✅ $personName ($percent%) — Eshik ochildi")
        post {
            try {
                Toast.makeText(context, "Xush kelibsiz, $personName ($percent%)! Eshik ochildi.", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {}
        }

        CoroutineScope(Dispatchers.IO).launch {
            DoorConfig.triggerEsp32Open(context)
            val stamped = DoorConfig.stampPhoto(rawBitmap, "$timeText | $personName | $percent% | OCHILDI", "#4CAF50")
            val (ok, msg) = DoorConfig.sendTelegramPhotoWithStatus(
                context,
                stamped,
                "✅ $personName eshikni ochdi!\n🎯 O'xshashlik: $percent%\n🕒 Vaqt: $timeText",
            )
            if (!ok) DoorConfig.addLog(context, "❌ TG xato: $msg")
        }
    }

    private fun handleStranger(rawBitmap: Bitmap, isSpoof: Boolean, percent: Int) {
        val timeText = SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.getDefault()).format(Date())
        val fileTimestamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.getDefault()).format(Date())
        val fileName = if (isSpoof) "SoxtaRasm_$fileTimestamp.jpg" else "Begona_$fileTimestamp.jpg"
        val stampLabel = if (isSpoof) "SOXTA RASM" else "BEGONA"
        val stamped = DoorConfig.stampPhoto(rawBitmap, "$timeText | $stampLabel | $percent%", "#F44336")

        savePhotoToGallery(stamped, fileName)
        DoorConfig.addLog(context, if (isSpoof) "🚨 SOXTA RASM ($percent%)" else "⚠️ BEGONA ($percent%) — Saqlandi")

        val tgCaption = if (isSpoof) {
            "🚨 DIQQAT! Kimdir soxta rasm bilan eshikni ochmoqchi bo'ldi!\n🎯 O'xshashlik: $percent%\n🕒 Vaqt: $timeText"
        } else {
            "⚠️ Eshik oldida begona odam!\n🎯 O'xshashlik: $percent%\n🕒 Vaqt: $timeText"
        }
        val (ok, msg) = DoorConfig.sendTelegramPhotoWithStatus(context, stamped, tgCaption)
        if (!ok) DoorConfig.addLog(context, "❌ TG xato: $msg")

        post {
            try {
                val toastMsg =
                    if (ok) {
                        if (isSpoof) "SOXTA RASM ($percent%)! Telegramga ketdi." else "Begona ($percent%)! Rasm Telegramga ketdi."
                    } else {
                        "Rasm saqlandi (TG: $msg)"
                    }
                Toast.makeText(context, toastMsg, Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {}
        }
    }

    private fun handleDoorbell(rawBitmap: Bitmap) {
        val timeText = SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.getDefault()).format(Date())
        val stamped = DoorConfig.stampPhoto(rawBitmap, "$timeText | QO'NG'IROQ CHALINDI", "#FF9800")
        savePhotoToGallery(stamped, "Qongiroq_${SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.getDefault()).format(Date())}.jpg")
        val (ok, msg) = DoorConfig.sendTelegramPhotoWithStatus(
            context,
            stamped,
            "🔔 Eshik qo'ng'irog'i chalindi! Kimdir eshik oldida kutmoqda.\n🕒 Vaqt: $timeText",
        )
        DoorConfig.addLog(context, if (ok) "🔔 Qo'ng'iroq + rasm yuborildi" else "🔔 Qo'ng'iroq (TG xato: $msg)")
        post {
            try {
                val toastMsg = if (ok) "🔔 Rasm Telegramga yuborildi!" else "❌ Telegram xato: $msg"
                Toast.makeText(context, toastMsg, Toast.LENGTH_LONG).show()
            } catch (_: Exception) {}
        }
    }

    private val analyzer =
        ImageAnalysis.Analyzer { image ->
            try {
                val currentTime = System.currentTimeMillis()
                val mediaImage = image.image
                if (mediaImage == null || isProcessing || currentTime - lastAnalyzedTime < FRAME_INTERVAL_MS) {
                    image.close()
                    return@Analyzer
                }
                lastAnalyzedTime = currentTime
                isProcessing = true

                // Xavfsiz piksel nusxalash (hech qachon BufferUnderflow xato bermaydi)
                val plane = image.planes[0]
                val buffer = plane.buffer
                buffer.rewind()
                val width = mediaImage.width
                val height = mediaImage.height
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride

                frameBitmap = createBitmap(width, height)
                if (rowStride == width * pixelStride) {
                    frameBitmap.copyPixelsFromBuffer(buffer)
                } else {
                    val rowBytes = width * pixelStride
                    val rowData = ByteArray(rowBytes)
                    val cleanBuffer = ByteBuffer.allocateDirect(rowBytes * height)
                    for (row in 0 until height) {
                        val rowStart = row * rowStride
                        if (rowStart + rowBytes <= buffer.capacity()) {
                            buffer.position(rowStart)
                            buffer.get(rowData, 0, rowBytes)
                            cleanBuffer.put(rowData)
                        }
                    }
                    cleanBuffer.rewind()
                    frameBitmap.copyPixelsFromBuffer(cleanBuffer)
                }

                if (!isImageTransformedInitialized) {
                    imageTransform = Matrix()
                    imageTransform.apply { postRotate(image.imageInfo.rotationDegrees.toFloat()) }
                    isImageTransformedInitialized = true
                }
                frameBitmap =
                    Bitmap.createBitmap(
                        frameBitmap,
                        0,
                        0,
                        frameBitmap.width,
                        frameBitmap.height,
                        imageTransform,
                        false,
                    )

                if (!isBoundingBoxTransformedInitialized && overlayWidth > 0 && overlayHeight > 0) {
                    boundingBoxTransform = Matrix()
                    boundingBoxTransform.apply {
                        setScale(
                            overlayWidth / frameBitmap.width.toFloat(),
                            overlayHeight / frameBitmap.height.toFloat(),
                        )
                        if (cameraFacing == CameraSelector.LENS_FACING_FRONT) {
                            postScale(
                                -1f,
                                1f,
                                overlayWidth.toFloat() / 2.0f,
                                overlayHeight.toFloat() / 2.0f,
                            )
                        }
                    }
                    isBoundingBoxTransformedInitialized = true
                }

                if (DoorConfig.doorbellRequested) {
                    DoorConfig.doorbellRequested = false
                    val bellSnapshot = frameBitmap.copy(Bitmap.Config.ARGB_8888, false)
                    CoroutineScope(Dispatchers.IO).launch {
                        handleDoorbell(bellSnapshot)
                    }
                }

                CoroutineScope(Dispatchers.Default).launch {
                    try {
                        val predictions = ArrayList<Prediction>()
                        val (metrics, results) =
                            viewModel.imageVectorUseCase.getNearestPersonName(
                                frameBitmap,
                                flatSearch,
                            )
                        val now = System.currentTimeMillis()
                        val numPeopleInDb = viewModel.getNumPeople().toInt()
                        val pauseActions = DoorConfig.isSettingsOpen

                        if (results.isNotEmpty()) {
                            lastFaceSeenTime = now
                            updateScreenBrightness(bright = true)
                        } else {
                            lastCandidateName = ""
                            consecutiveMatchCount = 0
                            if (now - lastFaceSeenTime > IDLE_DIM_DELAY_MS) {
                                updateScreenBrightness(bright = false)
                            }
                        }

                        results.forEach { (name, boundingBox, spoofResult, similarityPercent) ->
                            val box = boundingBox.toRectF()
                            val faceWidthRatio = boundingBox.width().toFloat() / frameBitmap.width.toFloat()
                            val isSpoof = DoorConfig.currentAntiSpoofEnabled && spoofResult != null && spoofResult.isSpoof
                            val isRecognized = name.isNotBlank() && name != "Not recognized" && numPeopleInDb > 0 && !isSpoof

                            var label: String
                            var isAuthorized = false

                            if (isRecognized) {
                                if (faceWidthRatio < MIN_AUTH_FACE_RATIO) {
                                    label = "$name ($similarityPercent%) - Yaqinroq"
                                    lastCandidateName = ""
                                    consecutiveMatchCount = 0
                                } else {
                                    if (lastCandidateName == name) {
                                        consecutiveMatchCount++
                                    } else {
                                        lastCandidateName = name
                                        consecutiveMatchCount = 1
                                    }
                                    isAuthorized = true
                                    if (!pauseActions && consecutiveMatchCount >= 2) {
                                        if (now - lastDoorOpenTime > DOOR_COOLDOWN_MS) {
                                            lastDoorOpenTime = now
                                            val snapshot = frameBitmap.copy(Bitmap.Config.ARGB_8888, false)
                                            triggerDoorOpen(name, similarityPercent, snapshot)
                                        }
                                        label =
                                            if (DoorConfig.isLockdownEnabled(context)) {
                                                "$name ($similarityPercent%) BLOK"
                                            } else {
                                                "$name ($similarityPercent%) OCHILDI"
                                            }
                                    } else {
                                        label = "$name ($similarityPercent%)..."
                                    }
                                }
                            } else {
                                lastCandidateName = ""
                                consecutiveMatchCount = 0
                                if (!pauseActions && faceWidthRatio >= MIN_STRANGER_FACE_RATIO) {
                                    if (now - lastStrangerSaveTime > STRANGER_COOLDOWN_MS) {
                                        lastStrangerSaveTime = now
                                        val snapshot = frameBitmap.copy(Bitmap.Config.ARGB_8888, false)
                                        CoroutineScope(Dispatchers.IO).launch {
                                            handleStranger(snapshot, isSpoof, similarityPercent)
                                        }
                                    }
                                }
                                label = if (isSpoof) "SOXTA RASM ($similarityPercent%)" else "BEGONA ($similarityPercent%)"
                            }

                            boundingBoxTransform.mapRect(box)
                            predictions.add(Prediction(box, label, isAuthorized))
                        }
                        withContext(Dispatchers.Main) {
                            viewModel.faceDetectionMetricsState.value = metrics
                            this@FaceDetectionOverlay.predictions = predictions.toTypedArray()
                            boundingBoxOverlay.invalidate()
                            isProcessing = false
                        }
                    } catch (e: Exception) {
                        e.printStackTrace()
                        isProcessing = false
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                isProcessing = false
            } finally {
                try {
                    image.close()
                } catch (_: Exception) {}
            }
        }

    data class Prediction(
        var bbox: RectF,
        var label: String,
        var isAuthorized: Boolean = false,
    )

    inner class BoundingBoxOverlay(
        context: Context,
    ) : SurfaceView(context),
        SurfaceHolder.Callback {
        private val greenBoxPaint =
            Paint().apply {
                color = Color.parseColor("#664CAF50")
                style = Paint.Style.FILL
            }
        private val redBoxPaint =
            Paint().apply {
                color = Color.parseColor("#66F44336")
                style = Paint.Style.FILL
            }
        private val labelBgPaint =
            Paint().apply {
                color = Color.argb(190, 0, 0, 0)
                style = Paint.Style.FILL
            }
        private val textPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                strokeWidth = 2.0f
                textSize = 36f
                color = Color.WHITE
            }

        override fun surfaceCreated(holder: SurfaceHolder) {}

        override fun surfaceChanged(
            holder: SurfaceHolder,
            format: Int,
            width: Int,
            height: Int,
        ) {}

        override fun surfaceDestroyed(holder: SurfaceHolder) {}

        override fun onDraw(canvas: Canvas) {
            predictions.forEach {
                val paint = if (it.isAuthorized) greenBoxPaint else redBoxPaint
                canvas.drawRoundRect(it.bbox, 16f, 16f, paint)
                val textY = if (it.bbox.top > 52f) it.bbox.top - 14f else it.bbox.bottom + 42f
                val textWidth = textPaint.measureText(it.label)
                canvas.drawRoundRect(
                    it.bbox.left - 8f,
                    textY - 36f,
                    it.bbox.left + textWidth + 12f,
                    textY + 10f,
                    10f,
                    10f,
                    labelBgPaint,
                )
                canvas.drawText(it.label, it.bbox.left, textY, textPaint)
            }
        }
    }
}

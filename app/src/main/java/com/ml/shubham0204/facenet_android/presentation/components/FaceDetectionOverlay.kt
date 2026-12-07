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
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.speech.tts.TextToSpeech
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

@SuppressLint("ViewConstructor")
@ExperimentalGetImage
class FaceDetectionOverlay(
    private val lifecycleOwner: LifecycleOwner,
    private val context: Context,
    private val viewModel: DetectScreenViewModel,
) : FrameLayout(context) {
    private val flatSearch: Boolean = false
    private var overlayWidth: Int = 0
    private var overlayHeight: Int = 0

    private var imageTransform: Matrix = Matrix()
    private var boundingBoxTransform: Matrix = Matrix()
    private var isImageTransformedInitialized = false
    private var isBoundingBoxTransformedInitialized = false

    private lateinit var frameBitmap: Bitmap
    private var isProcessing = false
    private var cameraFacing: Int? = null
    private lateinit var boundingBoxOverlay: BoundingBoxOverlay
    private lateinit var previewView: PreviewView

    // PRO taymerlar va filtrlar
    private var lastAnalyzedTime: Long = 0L
    private var lastDoorOpenTime: Long = 0L
    private var lastStrangerSaveTime: Long = 0L
    private var lastFaceSeenTime: Long = System.currentTimeMillis()
    private var lastCandidateName: String = ""
    private var consecutiveMatchCount: Int = 0
    private var currentBrightState: Boolean? = null

    private var tts: TextToSpeech? = null
    private var isTtsReady = false

    companion object {
        private const val FRAME_INTERVAL_MS = 350L        // Sekundiga ~3 kadr
        private const val DOOR_COOLDOWN_MS = 10_000L      // Eshik ochilgandan keyin 10 soniya kutish
        private const val STRANGER_COOLDOWN_MS = 15_000L  // Begona rasmini 15 soniyada 1 marta saqlash
        private const val IDLE_DIM_DELAY_MS = 8_000L      // 8 soniya odam ko'rinmasa ekran xiralashadi
        private const val MIN_AUTH_FACE_RATIO = 0.16f     // Eshik ochilishi uchun odam yaqin turishi shart
        private const val MIN_STRANGER_FACE_RATIO = 0.12f // Uzoqdagi mayda yuzlarni olmaslik
    }

    var predictions: Array<Prediction> = arrayOf()

    init {
        doOnLayout {
            overlayHeight = it.measuredHeight
            overlayWidth = it.measuredWidth
        }
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val res = tts?.setLanguage(Locale.US)
                isTtsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
            }
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        tts?.stop()
        tts?.shutdown()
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
        val enabled = DoorConfig.isNightBrightnessEnabled(context) && !DoorConfig.isSettingsOpen
        val desiredState: Boolean? = if (enabled) bright else null
        if (currentBrightState == desiredState) return
        currentBrightState = desiredState

        post {
            val window = findActivity(context)?.window ?: return@post
            val lp = window.attributes
            lp.screenBrightness = when (desiredState) {
                true -> 1.0f
                false -> 0.02f
                null -> WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            }
            window.attributes = lp
        }
    }

    private fun speakMessage(text: String, beepTone: Int) {
        post {
            try {
                val toneGen = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 100)
                toneGen.startTone(beepTone, 250)
            } catch (_: Exception) {}
            if (DoorConfig.isVoiceEnabled(context) && isTtsReady) {
                tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "door_tts")
            }
        }
    }

    fun initializeCamera(cameraFacing: Int) {
        this.cameraFacing = cameraFacing
        this.isImageTransformedInitialized = false
        this.isBoundingBoxTransformedInitialized = false
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        val previewView = PreviewView(context)
        val executor = ContextCompat.getMainExecutor(context)
        cameraProviderFuture.addListener(
            {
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
                frameAnalyzer.setAnalyzer(Executors.newSingleThreadExecutor(), analyzer)
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    cameraSelector,
                    preview,
                    frameAnalyzer,
                )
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

    private fun triggerDoorOpen(personName: String) {
        val timeNow = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        speakMessage("Welcome $personName. Door opened.", ToneGenerator.TONE_PROP_BEEP)
        post {
            Toast.makeText(context, "Xush kelibsiz, $personName! Eshik ochildi.", Toast.LENGTH_SHORT).show()
        }

        CoroutineScope(Dispatchers.IO).launch {
            DoorConfig.triggerEsp32Open(context)
            DoorConfig.sendTelegramMessage(context, "✅ $personName eshikni ochdi ($timeNow)")
        }
    }

    private fun handleStranger(bitmap: Bitmap, isSpoof: Boolean) {
        val timeText = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
        val fileTimestamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.getDefault()).format(Date())
        val fileName = if (isSpoof) "SoxtaRasm_$fileTimestamp.jpg" else "Begona_$fileTimestamp.jpg"

        if (isSpoof) {
            speakMessage("Access denied. Fake photo detected.", ToneGenerator.TONE_SUP_ERROR)
        } else {
            speakMessage("Unknown person.", ToneGenerator.TONE_PROP_ACK)
        }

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
                        bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
                    }
                }
            } else {
                val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "Eshik_Begonalar")
                if (!dir.exists()) dir.mkdirs()
                val file = File(dir, fileName)
                FileOutputStream(file).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
                }
            }
            post {
                val msg = if (isSpoof) "SOXTA RASM aniqlandi! Saqlandi." else "Begona odam! Rasm saqlandi."
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        val tgCaption = if (isSpoof) {
            "🚨 DIQQAT! Kimdir soxta rasm bilan eshikni ochmoqchi bo'ldi! ($timeText)"
        } else {
            "⚠️ Eshik oldida begona odam! ($timeText)"
        }
        DoorConfig.sendTelegramPhoto(context, bitmap, tgCaption)
    }

    private val analyzer =
        ImageAnalysis.Analyzer { image ->
            val currentTime = System.currentTimeMillis()
            if (isProcessing || currentTime - lastAnalyzedTime < FRAME_INTERVAL_MS) {
                image.close()
                return@Analyzer
            }
            lastAnalyzedTime = currentTime
            isProcessing = true

            frameBitmap = createBitmap(image.image!!.width, image.image!!.height)
            frameBitmap.copyPixelsFromBuffer(image.planes[0].buffer)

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

            if (!isBoundingBoxTransformedInitialized) {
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
            CoroutineScope(Dispatchers.Default).launch {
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

                results.forEach { (name, boundingBox, spoofResult) ->
                    val box = boundingBox.toRectF()
                    val faceWidthRatio = boundingBox.width().toFloat() / frameBitmap.width.toFloat()
                    val isSpoof = spoofResult != null && spoofResult.isSpoof
                    val isRecognized = name.isNotBlank() && name != "Not recognized" && numPeopleInDb > 0 && !isSpoof

                    var label: String
                    var isAuthorized = false

                    if (isRecognized) {
                        if (faceWidthRatio < MIN_AUTH_FACE_RATIO) {
                            label = "$name (Yaqinroq keling)"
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
                                    triggerDoorOpen(name)
                                }
                                label = "$name (ESHIK OCHILDI)"
                            } else {
                                label = "$name (Tekshirilmoqda...)"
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
                                    handleStranger(snapshot, isSpoof)
                                }
                            }
                        }
                        label = if (isSpoof) "SOXTA RASM!" else "BEGONA"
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
            }
            image.close()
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
        private val textPaint =
            Paint().apply {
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
                canvas.drawText(it.label, it.bbox.left, it.bbox.top - 12f, textPaint)
            }
        }
    }
}

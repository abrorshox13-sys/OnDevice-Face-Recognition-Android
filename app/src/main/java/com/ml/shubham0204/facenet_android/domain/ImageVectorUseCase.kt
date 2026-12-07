package com.ml.shubham0204.facenet_android.domain

import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import com.ml.shubham0204.facenet_android.DoorConfig
import com.ml.shubham0204.facenet_android.data.FaceImageRecord
import com.ml.shubham0204.facenet_android.data.ImagesVectorDB
import com.ml.shubham0204.facenet_android.data.RecognitionMetrics
import com.ml.shubham0204.facenet_android.domain.embeddings.FaceNet
import com.ml.shubham0204.facenet_android.domain.face_detection.BaseFaceDetector
import com.ml.shubham0204.facenet_android.domain.face_detection.FaceSpoofDetector
import org.koin.core.annotation.Single
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.time.DurationUnit
import kotlin.time.measureTimedValue

@Single
class ImageVectorUseCase(
    private val faceDetector: BaseFaceDetector,
    private val faceSpoofDetector: FaceSpoofDetector,
    private val imagesVectorDB: ImagesVectorDB,
    private val faceNet: FaceNet,
) {
    data class FaceRecognitionResult(
        val personName: String,
        val boundingBox: Rect,
        val spoofResult: FaceSpoofDetector.FaceSpoofResult? = null,
        val similarityPercent: Int = 0,
    )

    suspend fun addImage(
        personID: Long,
        personName: String,
        imageUri: Uri,
    ): Result<Boolean> {
        val faceDetectionResult = faceDetector.getCroppedFace(imageUri)
        if (faceDetectionResult.isSuccess) {
            val embedding = faceNet.getFaceEmbedding(faceDetectionResult.getOrNull()!!)
            imagesVectorDB.addFaceImageRecord(
                FaceImageRecord(
                    personID = personID,
                    personName = personName,
                    faceEmbedding = embedding,
                ),
            )
            return Result.success(true)
        } else {
            return Result.failure(faceDetectionResult.exceptionOrNull()!!)
        }
    }

    suspend fun getNearestPersonName(
        frameBitmap: Bitmap,
        flatSearch: Boolean,
    ): Pair<RecognitionMetrics?, List<FaceRecognitionResult>> {
        val (faceDetectionResult, t1) =
            measureTimedValue {
                try {
                    faceDetector.getAllCroppedFaces(frameBitmap)
                } catch (e: Exception) {
                    e.printStackTrace()
                    emptyList()
                }
            }
        val faceRecognitionResults = ArrayList<FaceRecognitionResult>()
        var avgT2 = 0L
        var avgT3 = 0L
        var avgT4 = 0L

        for (result in faceDetectionResult) {
            try {
                val (croppedBitmap, boundingBox) = result
                val (embedding, t2) = measureTimedValue { faceNet.getFaceEmbedding(croppedBitmap) }
                avgT2 += t2.toLong(DurationUnit.MILLISECONDS)

                val (recognitionResult, t3) =
                    measureTimedValue { imagesVectorDB.getNearestEmbeddingPersonName(embedding, flatSearch) }
                avgT3 += t3.toLong(DurationUnit.MILLISECONDS)
                if (recognitionResult == null) {
                    faceRecognitionResults.add(FaceRecognitionResult("Not recognized", boundingBox, null, 0))
                    continue
                }

                val spoofResult =
                    if (DoorConfig.currentAntiSpoofEnabled) {
                        try {
                            faceSpoofDetector.detectSpoof(frameBitmap, boundingBox)
                        } catch (e: Exception) {
                            e.printStackTrace()
                            null
                        }
                    } else {
                        null
                    }
                if (spoofResult != null) {
                    avgT4 += spoofResult.timeMillis
                }

                val distance = cosineDistance(embedding, recognitionResult.faceEmbedding)
                val percent = (distance.coerceIn(0f, 1f) * 100).toInt()

                if (distance >= DoorConfig.currentThresholdRatio) {
                    faceRecognitionResults.add(
                        FaceRecognitionResult(recognitionResult.personName, boundingBox, spoofResult, percent),
                    )
                } else {
                    faceRecognitionResults.add(
                        FaceRecognitionResult("Not recognized", boundingBox, spoofResult, percent),
                    )
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
        val metrics =
            if (faceDetectionResult.isNotEmpty()) {
                RecognitionMetrics(
                    timeFaceDetection = t1.toLong(DurationUnit.MILLISECONDS),
                    timeFaceEmbedding = avgT2 / faceDetectionResult.size,
                    timeVectorSearch = avgT3 / faceDetectionResult.size,
                    timeFaceSpoofDetection = avgT4 / faceDetectionResult.size,
                )
            } else {
                null
            }

        return Pair(metrics, faceRecognitionResults)
    }

    private fun cosineDistance(
        x1: FloatArray,
        x2: FloatArray,
    ): Float {
        var mag1 = 0.0f
        var mag2 = 0.0f
        var product = 0.0f
        for (i in x1.indices) {
            mag1 += x1[i].pow(2)
            mag2 += x2[i].pow(2)
            product += x1[i] * x2[i]
        }
        mag1 = sqrt(mag1)
        mag2 = sqrt(mag2)
        if (mag1 == 0f || mag2 == 0f) return 0f
        return product / (mag1 * mag2)
    }

    fun removeImages(personID: Long) {
        imagesVectorDB.removeFaceRecordsWithPersonID(personID)
    }
}

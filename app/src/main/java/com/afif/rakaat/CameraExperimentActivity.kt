package com.afif.rakaat

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.pose.Pose
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.PoseLandmark
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class CameraExperimentActivity : AppCompatActivity() {
    private lateinit var previewView: PreviewView
    private lateinit var overlay: PoseOverlayView
    private lateinit var status: TextView
    private lateinit var cameraExecutor: ExecutorService

    @Volatile
    private var closed = false

    private var cameraProvider: ProcessCameraProvider? = null

    private val detectorDelegate = lazy {
        PoseDetection.getClient(
            PoseDetectorOptions.Builder()
                .setDetectorMode(PoseDetectorOptions.STREAM_MODE)
                .build()
        )
    }
    private val detector by detectorDelegate

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted && !closed) {
                startCamera()
            } else if (!closed) {
                status.text = "Izin kamera belum diberikan."
                Toast.makeText(
                    this,
                    "Izinkan kamera untuk menjalankan eksperimen.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cameraExecutor = Executors.newSingleThreadExecutor()

        previewView = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FIT_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
        overlay = PoseOverlayView(this)
        status = TextView(this).apply {
            text = "Menyiapkan kamera depan…"
            textSize = 15f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(24, 16, 24, 16)
            setBackgroundColor(0x99000000.toInt())
        }

        val poseOverlayView: View = overlay
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(previewView, FrameLayout.LayoutParams(-1, -1))
            addView(poseOverlayView, FrameLayout.LayoutParams(-1, -1))
        }

        val top = TextView(this).apply {
            text = "EKSPERIMEN KAMERA DEPAN  •  Jarak uji ±1 meter"
            textSize = 14f
            setTextColor(Color.WHITE)
            setPadding(18, 16, 18, 16)
            setBackgroundColor(0x99000000.toInt())
        }
        root.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        root.addView(status, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        val back = TextView(this).apply {
            text = "‹  Kembali"
            textSize = 16f
            setTextColor(Color.WHITE)
            setPadding(20, 18, 20, 18)
            setBackgroundColor(0x99000000.toInt())
            setOnClickListener { finish() }
        }
        root.addView(
            back,
            FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
                topMargin = 54
            }
        )
        setContentView(root)

        if (
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun startCamera() {
        if (closed) return
        status.text = "Menghubungkan kamera depan…"

        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            if (closed) return@addListener

            try {
                val provider = providerFuture.get()
                cameraProvider = provider

                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }

                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()

                analysis.setAnalyzer(cameraExecutor) { proxy ->
                    if (closed) {
                        proxy.close()
                        return@setAnalyzer
                    }

                    val mediaImage = proxy.image
                    if (mediaImage == null) {
                        proxy.close()
                        return@setAnalyzer
                    }

                    try {
                        val rotation = proxy.imageInfo.rotationDegrees
                        val swapped = rotation == 90 || rotation == 270
                        val imageWidth = if (swapped) proxy.height else proxy.width
                        val imageHeight = if (swapped) proxy.width else proxy.height
                        val inputImage = InputImage.fromMediaImage(mediaImage, rotation)

                        detector.process(inputImage)
                            .addOnSuccessListener { pose ->
                                if (!closed) {
                                    overlay.post {
                                        if (!closed) {
                                            overlay.setPose(pose, imageWidth, imageHeight)
                                        }
                                    }

                                    runOnUiThread {
                                        if (closed) return@runOnUiThread
                                        val count = pose.allPoseLandmarks.size
                                        status.text = if (count >= 20) {
                                            "Tubuh terdeteksi • $count titik pose\n" +
                                                "Coba berdiri, rukuk, lalu sujud. " +
                                                "Hitungan belum diaktifkan."
                                        } else {
                                            "Titik pose terbaca: $count • " +
                                                "Pastikan seluruh tubuh masuk kamera."
                                        }
                                    }
                                }
                            }
                            .addOnFailureListener {
                                if (!closed) {
                                    runOnUiThread {
                                        if (!closed) {
                                            status.text =
                                                "Pose belum terbaca. Atur ulang posisi HP dan pencahayaan."
                                        }
                                    }
                                }
                            }
                            .addOnCompleteListener {
                                proxy.close()
                            }
                    } catch (_: Exception) {
                        proxy.close()
                    }
                }

                provider.unbindAll()
                provider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_FRONT_CAMERA,
                    preview,
                    analysis
                )
                status.text = "Kamera aktif. Berdiri sekitar 1 meter di depan HP."
            } catch (e: Exception) {
                if (!closed) {
                    status.text =
                        "Kamera gagal dibuka: ${e.localizedMessage ?: "kesalahan tidak diketahui"}"
                }
            }
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onDestroy() {
        closed = true
        try {
            cameraProvider?.unbindAll()
        } catch (_: Exception) {
            // Kamera mungkin sudah dilepas oleh lifecycle.
        }

        if (::cameraExecutor.isInitialized) {
            cameraExecutor.shutdown()
        }
        if (detectorDelegate.isInitialized()) {
            try {
                detector.close()
            } catch (_: Exception) {
                // Detector mungkin sudah ditutup oleh proses sebelumnya.
            }
        }

        super.onDestroy()
    }
}

private class PoseOverlayView(context: android.content.Context) : View(context) {
    private val pointPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(244, 201, 93)
        style = Paint.Style.FILL
    }

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(69, 220, 165)
        strokeWidth = 5f
        style = Paint.Style.STROKE
    }

    @Volatile
    private var points: List<Pair<Float, Float>> = emptyList()

    @Volatile
    private var imageWidth = 1

    @Volatile
    private var imageHeight = 1

    @Volatile
    private var connections: List<Pair<Int, Int>> = emptyList()

    fun setPose(pose: Pose, width: Int, height: Int) {
        imageWidth = width.coerceAtLeast(1)
        imageHeight = height.coerceAtLeast(1)

        val landmarks = pose.allPoseLandmarks
        points = landmarks.map { it.position.x to it.position.y }

        val byType = landmarks.associateBy { it.landmarkType }
        val pairs = listOf(
            PoseLandmark.LEFT_SHOULDER to PoseLandmark.RIGHT_SHOULDER,
            PoseLandmark.LEFT_SHOULDER to PoseLandmark.LEFT_ELBOW,
            PoseLandmark.LEFT_ELBOW to PoseLandmark.LEFT_WRIST,
            PoseLandmark.RIGHT_SHOULDER to PoseLandmark.RIGHT_ELBOW,
            PoseLandmark.RIGHT_ELBOW to PoseLandmark.RIGHT_WRIST,
            PoseLandmark.LEFT_SHOULDER to PoseLandmark.LEFT_HIP,
            PoseLandmark.RIGHT_SHOULDER to PoseLandmark.RIGHT_HIP,
            PoseLandmark.LEFT_HIP to PoseLandmark.RIGHT_HIP,
            PoseLandmark.LEFT_HIP to PoseLandmark.LEFT_KNEE,
            PoseLandmark.LEFT_KNEE to PoseLandmark.LEFT_ANKLE,
            PoseLandmark.RIGHT_HIP to PoseLandmark.RIGHT_KNEE,
            PoseLandmark.RIGHT_KNEE to PoseLandmark.RIGHT_ANKLE
        )

        connections = pairs.mapNotNull { (start, end) ->
            val startIndex = landmarks.indexOf(byType[start])
            val endIndex = landmarks.indexOf(byType[end])
            if (startIndex >= 0 && endIndex >= 0) {
                startIndex to endIndex
            } else {
                null
            }
        }

        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val currentPoints = points
        if (currentPoints.isEmpty()) return

        val scale = minOf(
            width / imageWidth.toFloat(),
            height / imageHeight.toFloat()
        )
        val offsetX = (width - imageWidth * scale) / 2f
        val offsetY = (height - imageHeight * scale) / 2f

        // Preview kamera depan dicerminkan; overlay mengikuti arah preview.
        fun mappedX(x: Float): Float = offsetX + (imageWidth - x) * scale
        fun mappedY(y: Float): Float = offsetY + y * scale
        fun pointX(index: Int): Float = mappedX(currentPoints[index].first)
        fun pointY(index: Int): Float = mappedY(currentPoints[index].second)

        connections.forEach { (start, end) ->
            if (start in currentPoints.indices && end in currentPoints.indices) {
                canvas.drawLine(
                    pointX(start),
                    pointY(start),
                    pointX(end),
                    pointY(end),
                    linePaint
                )
            }
        }

        currentPoints.forEach { (x, y) ->
            canvas.drawCircle(mappedX(x), mappedY(y), 7f, pointPaint)
        }
    }
}

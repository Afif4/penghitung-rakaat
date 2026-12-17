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
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class CameraExperimentActivity : AppCompatActivity() {
    private lateinit var previewView: PreviewView
    private lateinit var overlay: PoseOverlayView
    private lateinit var status: TextView
    private lateinit var cameraExecutor: ExecutorService
    private val detector by lazy {
        PoseDetection.getClient(
            PoseDetectorOptions.Builder()
                .setDetectorMode(PoseDetectorOptions.STREAM_MODE)
                .build()
        )
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startCamera()
            else {
                status.text = "Izin kamera belum diberikan."
                Toast.makeText(this, "Izinkan kamera untuk menjalankan eksperimen.", Toast.LENGTH_LONG).show()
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

        val root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)
        root.addView(previewView, FrameLayout.LayoutParams(-1, -1))
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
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
        root.addView(back, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
            topMargin = 54
        })
        setContentView(root)

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun startCamera() {
        status.text = "Menghubungkan kamera depan…"
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            try {
                val provider = providerFuture.get()
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(cameraExecutor) { proxy ->
                    val mediaImage = proxy.image
                    if (mediaImage == null) {
                        proxy.close()
                    } else {
                        val image = InputImage.fromMediaImage(mediaImage, proxy.imageInfo.rotationDegrees)
                        detector.process(image)
                            .addOnSuccessListener { pose ->
                                overlay.post { overlay.setPose(pose) }
                                runOnUiThread {
                                    val count = pose.allPoseLandmarks.size
                                    status.text = if (count >= 20) {
                                        "Tubuh terdeteksi • $count titik pose\nCoba berdiri, rukuk, lalu sujud. Hitungan belum diaktifkan."
                                    } else {
                                        "Titik pose terbaca: $count • Pastikan seluruh tubuh masuk kamera."
                                    }
                                }
                            }
                            .addOnFailureListener {
                                runOnUiThread { status.text = "Pose belum terbaca. Atur ulang posisi HP dan pencahayaan." }
                            }
                            .addOnCompleteListener { proxy.close() }
                    }
                }
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, preview, analysis)
                status.text = "Kamera aktif. Berdiri sekitar 1 meter di depan HP."
            } catch (e: Exception) {
                status.text = "Kamera gagal dibuka: ${e.localizedMessage ?: "kesalahan tidak diketahui"}"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onDestroy() {
        if (::cameraExecutor.isInitialized) cameraExecutor.shutdown()
        detector.close()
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
    @Volatile private var points: List<Pair<Float, Float>> = emptyList()
    @Volatile private var connections: List<Pair<Int, Int>> = emptyList()

    constructor() : super(null)

    constructor(context: android.content.Context) : super(context)

    fun setPose(pose: Pose) {
        val landmarks = pose.allPoseLandmarks
        points = landmarks.map { it.position.x to it.position.y }
        val byType = landmarks.associateBy { it.landmarkType }
        val pairs = listOf(
            com.google.mlkit.vision.pose.PoseLandmark.LEFT_SHOULDER to com.google.mlkit.vision.pose.PoseLandmark.RIGHT_SHOULDER,
            com.google.mlkit.vision.pose.PoseLandmark.LEFT_SHOULDER to com.google.mlkit.vision.pose.PoseLandmark.LEFT_ELBOW,
            com.google.mlkit.vision.pose.PoseLandmark.LEFT_ELBOW to com.google.mlkit.vision.pose.PoseLandmark.LEFT_WRIST,
            com.google.mlkit.vision.pose.PoseLandmark.RIGHT_SHOULDER to com.google.mlkit.vision.pose.PoseLandmark.RIGHT_ELBOW,
            com.google.mlkit.vision.pose.PoseLandmark.RIGHT_ELBOW to com.google.mlkit.vision.pose.PoseLandmark.RIGHT_WRIST,
            com.google.mlkit.vision.pose.PoseLandmark.LEFT_SHOULDER to com.google.mlkit.vision.pose.PoseLandmark.LEFT_HIP,
            com.google.mlkit.vision.pose.PoseLandmark.RIGHT_SHOULDER to com.google.mlkit.vision.pose.PoseLandmark.RIGHT_HIP,
            com.google.mlkit.vision.pose.PoseLandmark.LEFT_HIP to com.google.mlkit.vision.pose.PoseLandmark.RIGHT_HIP,
            com.google.mlkit.vision.pose.PoseLandmark.LEFT_HIP to com.google.mlkit.vision.pose.PoseLandmark.LEFT_KNEE,
            com.google.mlkit.vision.pose.PoseLandmark.LEFT_KNEE to com.google.mlkit.vision.pose.PoseLandmark.LEFT_ANKLE,
            com.google.mlkit.vision.pose.PoseLandmark.RIGHT_HIP to com.google.mlkit.vision.pose.PoseLandmark.RIGHT_KNEE,
            com.google.mlkit.vision.pose.PoseLandmark.RIGHT_KNEE to com.google.mlkit.vision.pose.PoseLandmark.RIGHT_ANKLE
        )
        connections = pairs.mapNotNull { (a, b) ->
            val ia = landmarks.indexOf(byType[a])
            val ib = landmarks.indexOf(byType[b])
            if (ia >= 0 && ib >= 0) ia to ib else null
        }
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val pts = points
        if (pts.isEmpty()) return
        val maxX = (pts.maxOfOrNull { it.first } ?: 1f).coerceAtLeast(1f)
        val maxY = (pts.maxOfOrNull { it.second } ?: 1f).coerceAtLeast(1f)
        val scale = minOf(width / maxX, height / maxY)
        val offsetX = (width - maxX * scale) / 2f
        val offsetY = (height - maxY * scale) / 2f
        fun px(i: Int) = offsetX + pts[i].first * scale
        fun py(i: Int) = offsetY + pts[i].second * scale
        connections.forEach { (a, b) ->
            if (a in pts.indices && b in pts.indices) canvas.drawLine(px(a), py(a), px(b), py(b), linePaint)
        }
        pts.forEach { (x, y) -> canvas.drawCircle(offsetX + x * scale, offsetY + y * scale, 7f, pointPaint) }
    }
}

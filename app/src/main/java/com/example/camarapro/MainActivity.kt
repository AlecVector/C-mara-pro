package com.example.camarapro

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Color
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.Surface
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import kotlin.math.pow
import kotlin.math.roundToInt

@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
class MainActivity : ComponentActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var proPanel: LinearLayout
    private lateinit var status: TextView
    private lateinit var shutterButton: Button

    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null

    private var cameraIds = listOf<String>()
    private var cameraIndex = 0
    private var videoMode = false
    private var proMode = false
    private var rotation = Surface.ROTATION_0

    // Ajustes Pro. null = automático
    private var iso: Int? = null
    private var shutterNs: Long? = null
    private var focusDiopters: Float? = null
    private var whiteBalance = CaptureRequest.CONTROL_AWB_MODE_AUTO

    private val permissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result[Manifest.permission.CAMERA] == true || granted(Manifest.permission.CAMERA)) startCamera()
        else toast("Sin permiso de cámara la app no puede funcionar")
    }

    private val orientationListener by lazy {
        object : OrientationEventListener(this) {
            override fun onOrientationChanged(degrees: Int) {
                if (degrees == ORIENTATION_UNKNOWN) return
                rotation = when (degrees) {
                    in 45..134 -> Surface.ROTATION_270
                    in 135..224 -> Surface.ROTATION_180
                    in 225..314 -> Surface.ROTATION_90
                    else -> Surface.ROTATION_0
                }
                imageCapture?.targetRotation = rotation
                // No se cambia la rotación mientras se graba
                if (recording == null) videoCapture?.targetRotation = rotation
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        if (granted(Manifest.permission.CAMERA)) startCamera()
        else permissions.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
    }

    override fun onStart() { super.onStart(); orientationListener.enable() }
    override fun onStop() { orientationListener.disable(); stopRecording(); super.onStop() }

    // ---------- Interfaz ----------

    @SuppressLint("ClickableViewAccessibility")
    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            fitsSystemWindows = true
        }
        status = TextView(this).apply { setTextColor(Color.WHITE); setPadding(24, 12, 24, 12) }
        previewView = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FIT_CENTER }
        proPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 8, 24, 8) }
        val proScroll = ScrollView(this).apply { addView(proPanel); visibility = View.GONE }

        previewView.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_UP && focusDiopters == null) {
                val point = previewView.meteringPointFactory.createPoint(event.x, event.y)
                camera?.cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(point).build())
            }
            true
        }

        shutterButton = button("TOMAR FOTO") { if (videoMode) toggleRecording() else takePhoto() }
        val modes = row(
            button("Foto") { switchMode(false) },
            button("Video") { switchMode(true) },
            button("Pro") {
                proMode = !proMode
                proScroll.visibility = if (proMode) View.VISIBLE else View.GONE
                if (!proMode) { resetManual(); buildProPanel() }
            }
        )
        val extras = row(
            button("Cambiar cámara") { nextCamera() },
            button("Análisis") { showReport() }
        )

        root.addView(status)
        root.addView(previewView, LinearLayout.LayoutParams(-1, 0, 3f))
        root.addView(proScroll, LinearLayout.LayoutParams(-1, 0, 2f))
        root.addView(modes)
        root.addView(shutterButton, LinearLayout.LayoutParams(-1, -2))
        root.addView(extras)
        setContentView(root)
    }

    private fun button(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        setOnClickListener { action() }
    }

    private fun row(vararg views: View) = LinearLayout(this).apply {
        gravity = Gravity.CENTER
        views.forEach { addView(it, LinearLayout.LayoutParams(0, -2, 1f)) }
    }

    private fun showReport() {
        val text = TextView(this).apply { text = CameraReport.build(this@MainActivity); setPadding(48, 24, 48, 24) }
        AlertDialog.Builder(this)
            .setTitle("Tu hardware")
            .setView(ScrollView(this).apply { addView(text) })
            .setPositiveButton("Cerrar", null)
            .show()
    }

    // ---------- Cámara ----------

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val p = future.get()
            provider = p
            // Primero las traseras
            cameraIds = p.availableCameraInfos
                .sortedBy { if (it.lensFacing == CameraSelector.LENS_FACING_BACK) 0 else 1 }
                .map { Camera2CameraInfo.from(it).cameraId }
            bind()
        }, mainExecutor)
    }

    private fun bind() {
        val p = provider ?: return
        val id = cameraIds.getOrNull(cameraIndex) ?: return
        val selector = CameraSelector.Builder()
            .addCameraFilter { list -> list.filter { Camera2CameraInfo.from(it).cameraId == id } }
            .build()
        val preview = Preview.Builder().build()
        preview.setSurfaceProvider(previewView.surfaceProvider)
        p.unbindAll()
        imageCapture = null
        videoCapture = null

        try {
            val info = p.availableCameraInfos.first { Camera2CameraInfo.from(it).cameraId == id }
            camera = if (videoMode) {
                val capabilities = Recorder.getVideoCapabilities(info)
                val recorder = Recorder.Builder()
                    .setQualitySelector(
                        QualitySelector.from(Quality.HIGHEST, FallbackStrategy.lowerQualityOrHigherThan(Quality.FHD))
                    )
                    .build()
                val video = VideoCapture.Builder(recorder)
                    .setVideoStabilizationEnabled(capabilities.isStabilizationSupported)
                    .build()
                video.targetRotation = rotation
                videoCapture = video
                p.bindToLifecycle(this, selector, preview, video)
            } else {
                val resolution = ResolutionSelector.Builder()
                    .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                    .setAllowedResolutionMode(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE)
                    .build()
                val photo = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setResolutionSelector(resolution)
                    .setJpegQuality(100)
                    .setTargetRotation(rotation)
                    .build()
                imageCapture = photo
                p.bindToLifecycle(this, selector, preview, photo)
            }
            resetManual()
            buildProPanel()
            status.text = "Cámara $id · ${if (videoMode) "Video" else "Foto"}"
        } catch (e: Exception) {
            camera = null
            status.text = "No se pudo abrir la cámara $id: ${e.message}"
        }
    }

    private fun switchMode(video: Boolean) {
        if (recording != null) return toast("Detén la grabación primero")
        videoMode = video
        shutterButton.text = if (video) "GRABAR" else "TOMAR FOTO"
        bind()
    }

    private fun nextCamera() {
        if (recording != null) return toast("Detén la grabación primero")
        if (cameraIds.isEmpty()) return
        cameraIndex = (cameraIndex + 1) % cameraIds.size
        bind()
    }

    // ---------- Foto y video ----------

    private fun mediaValues(mime: String, folder: String) = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "CamaraPro_${System.currentTimeMillis()}")
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
    }

    private fun takePhoto() {
        val capture = imageCapture ?: return
        val options = ImageCapture.OutputFileOptions.Builder(
            contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            mediaValues("image/jpeg", "Pictures/CamaraPro")
        ).build()
        capture.takePicture(options, mainExecutor, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(results: ImageCapture.OutputFileResults) = toast("Foto guardada")
            override fun onError(e: ImageCaptureException) = toast("Error: ${e.message}")
        })
    }

    private fun toggleRecording() {
        if (recording != null) return stopRecording()
        val video = videoCapture ?: return
        val options = MediaStoreOutputOptions.Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(mediaValues("video/mp4", "Movies/CamaraPro"))
            .build()
        var pending = video.output.prepareRecording(this, options)
        if (granted(Manifest.permission.RECORD_AUDIO)) pending = pending.withAudioEnabled()
        recording = pending.start(mainExecutor) { event ->
            if (event is VideoRecordEvent.Finalize) {
                recording = null
                shutterButton.text = "GRABAR"
                toast(if (event.hasError()) "Error al grabar (${event.error})" else "Video guardado")
            }
        }
        shutterButton.text = "DETENER"
    }

    private fun stopRecording() {
        recording?.stop()
    }

    // ---------- Modo Pro ----------

    private fun resetManual() {
        iso = null
        shutterNs = null
        focusDiopters = null
        whiteBalance = CaptureRequest.CONTROL_AWB_MODE_AUTO
        camera?.let {
            Camera2CameraControl.from(it.cameraControl).clearCaptureRequestOptions()
            it.cameraControl.setExposureCompensationIndex(0)
            it.cameraControl.setZoomRatio(1f)
        }
    }

    /** Solo crea los controles que esta cámara realmente soporta. */
    private fun buildProPanel() {
        proPanel.removeAllViews()
        val cam = camera ?: return
        val info = Camera2CameraInfo.from(cam.cameraInfo)

        cam.cameraInfo.zoomState.value?.let { zoom ->
            val min = zoom.minZoomRatio
            val max = zoom.maxZoomRatio
            val start = if (max > min) ((1f - min) / (max - min) * 1000).roundToInt() else 0
            slider("Zoom", 1000, start, "1.0x") { step ->
                val ratio = min + (max - min) * step / 1000f
                cam.cameraControl.setZoomRatio(ratio)
                "%.1fx".format(ratio)
            }
        }

        val ev = cam.cameraInfo.exposureState
        if (ev.isExposureCompensationSupported) {
            val range = ev.exposureCompensationRange
            slider("Compensación EV (con exposición automática)", range.upper - range.lower, -range.lower, "0") { step ->
                val index = range.lower + step
                cam.cameraControl.setExposureCompensationIndex(index)
                "%+.1f".format(index * ev.exposureCompensationStep.toFloat())
            }
        }

        val isoRange = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        val timeRange = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        val capabilities = info.getCameraCharacteristic(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
        val manualSensor = capabilities?.contains(
            CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR
        ) == true

        if (manualSensor && isoRange != null && timeRange != null) {
            // Escala logarítmica: cada tramo del control equivale a la misma cantidad de pasos de luz
            val isoRatio = isoRange.upper.toDouble() / isoRange.lower
            slider("ISO", 1000, 0, "Auto") { step ->
                val value = (isoRange.lower * isoRatio.pow(step / 1000.0)).roundToInt()
                iso = value
                applyManual()
                value.toString()
            }
            val shortest = timeRange.lower
            val longest = minOf(timeRange.upper, 1_000_000_000L).coerceAtLeast(shortest)
            val timeRatio = longest.toDouble() / shortest
            slider("Velocidad de obturación", 1000, 0, "Auto") { step ->
                val value = (shortest * timeRatio.pow(step / 1000.0)).toLong()
                shutterNs = value
                applyManual()
                CameraReport.shutter(value)
            }
        } else {
            label("Esta cámara no permite ISO ni obturación manual")
        }

        val closest = info.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        if (closest > 0f) {
            slider("Enfoque (izquierda: lejos · derecha: cerca)", 1000, 0, "Auto") { step ->
                focusDiopters = closest * step / 1000f
                applyManual()
                if (step == 0) "Infinito" else "%.2f m".format(1f / focusDiopters!!)
            }
        }

        val names = mapOf(
            CaptureRequest.CONTROL_AWB_MODE_AUTO to "Auto",
            CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT to "Incandescente",
            CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT to "Fluorescente",
            CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT to "Luz de día",
            CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT to "Nublado",
            CaptureRequest.CONTROL_AWB_MODE_SHADE to "Sombra"
        )
        val modes = info.getCameraCharacteristic(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)
            ?.filter { it in names } ?: emptyList()
        if (modes.size > 1) {
            var current = 0
            lateinit var wb: Button
            wb = button("Balance de blancos: Auto") {
                current = (current + 1) % modes.size
                whiteBalance = modes[current]
                wb.text = "Balance de blancos: ${names[whiteBalance]}"
                applyManual()
            }
            proPanel.addView(wb)
        }

        proPanel.addView(button("Volver todo a automático") { resetManual(); buildProPanel() })
    }

    private fun applyManual() {
        val cam = camera ?: return
        val info = Camera2CameraInfo.from(cam.cameraInfo)
        val options = CaptureRequestOptions.Builder()
        options.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, whiteBalance)

        // Al fijar ISO u obturación se apaga la exposición automática, así que se envían los dos
        if (iso != null || shutterNs != null) {
            val isoRange = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)!!
            val time = shutterNs ?: 16_666_666L // 1/60 s
            options.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            options.setCaptureRequestOption(
                CaptureRequest.SENSOR_SENSITIVITY, iso ?: 400.coerceIn(isoRange.lower, isoRange.upper)
            )
            options.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, time)
            options.setCaptureRequestOption(CaptureRequest.SENSOR_FRAME_DURATION, maxOf(time, 33_333_333L))
        }
        focusDiopters?.let {
            options.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            options.setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, it)
        }
        Camera2CameraControl.from(cam.cameraControl).setCaptureRequestOptions(options.build())
    }

    private fun label(value: String): TextView {
        val view = TextView(this).apply { text = value; setTextColor(Color.WHITE) }
        proPanel.addView(view)
        return view
    }

    private fun slider(name: String, max: Int, start: Int, initial: String, onChange: (Int) -> String) {
        val title = label("$name: $initial")
        val bar = SeekBar(this).apply {
            this.max = max
            progress = start
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, value: Int, fromUser: Boolean) {
                    if (fromUser) title.text = "$name: ${onChange(value)}"
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }
        proPanel.addView(bar)
    }

    private fun granted(permission: String) =
        checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}

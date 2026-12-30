package com.glasscam.gioo

import android.Manifest.permission.*
import android.annotation.SuppressLint
import android.content.ContentValues
import android.os.*
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.*
import androidx.camera.extensions.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import androidx.camera.view.*
import androidx.camera.view.video.AudioConfig
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.unit.*
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import android.graphics.Bitmap
import android.graphics.Matrix
import android.hardware.*
import android.hardware.camera2.CameraCharacteristics as CC
import android.hardware.camera2.CaptureRequest as CR
import android.media.*
import android.net.Uri
import androidx.camera.camera2.interop.*
import androidx.compose.animation.*

private val Gold = Color(0xFFFFD60A)
private fun Modifier.glass(r: Int = 30) = clip(RoundedCornerShape(r.dp))
    .background(Brush.verticalGradient(listOf(Color(0x66FFFFFF), Color(0x33202430))))
    .border(1.dp, Brush.linearGradient(listOf(Color(0xAAFFFFFF), Color(0x22FFFFFF))), RoundedCornerShape(r.dp))

@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
class MainActivity : ComponentActivity() {
    private lateinit var cam: LifecycleCameraController
    private var ext: ExtensionsManager? = null
    private var recording: Recording? = null
    private var lapse: Job? = null
    private var zoomJob: Job? = null

    private val modes = listOf("Foto", "Video", "Potret", "Malam", "Sinematik", "Gerak lambat", "Selang waktu", "Xpan", "360°", "Pro", "XML GCam")
    private var mode by mutableStateOf("Foto")
    private var flash by mutableStateOf("Mati")
    private var anim by mutableStateOf("Halus")
    private var live by mutableStateOf(false)
    private var liveSec by mutableStateOf(3f)
    private var full by mutableStateOf(false)
    private var front by mutableStateOf(false)
    private var busy by mutableStateOf(false)
    private var panel by mutableStateOf(false)
    private var zoom by mutableStateOf(1f)
    private var ev by mutableStateOf(0f)

    private val videoModes = listOf("Video", "Sinematik", "Gerak lambat")
    private var lite by mutableStateOf(false)
    private var lutOn by mutableStateOf(false)
    private var manual by mutableStateOf(false)
    private var iso by mutableStateOf(.2f)
    private var shut by mutableStateOf(.5f)
    private var focus by mutableStateOf(-1f)
    private var shots by mutableStateOf(0)
    private var blink by mutableStateOf(0)
    private var lut: FloatArray? = null
    private var lutN = 0
    private var pano: SensorEventListener? = null

    private val pick = registerForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) runCatching { load(contentResolver.openInputStream(u)!!.bufferedReader().use { it.readText() }) }
            .onFailure { toast("File tidak bisa dibaca") }
    }

    private var timer by mutableStateOf(0)
    private var count by mutableStateOf(0)
    private var grid by mutableStateOf(false)
    private var timerJob: Job? = null
    private val prefs by lazy { getSharedPreferences("glasscam", MODE_PRIVATE) }

    private fun tap() {
        window.decorView.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
        if (count > 0) { timerJob?.cancel(); count = 0; return }
        if (timer == 0 || busy) return shutter()
        timerJob = lifecycleScope.launch {
            count = timer
            while (count > 0) { delay(1000); count-- }
            shutter()
        }
    }

    override fun onStop() {
        super.onStop()
        timerJob?.cancel(); count = 0
        prefs.edit().putString("flash", flash).putString("anim", anim).putInt("timer", timer)
            .putFloat("liveSec", liveSec).putBoolean("grid", grid).putBoolean("lite", lite)
            .putString("quality", quality).putBoolean("mirror", mirror).putBoolean("level", level)
            .putBoolean("stab", stab).putBoolean("keep", keep).putFloat("scale", scale).putString("mode", mode)
            .putBoolean("full", full).putBoolean("live", live).apply()
    }

    private var page by mutableStateOf("")
    private var quality by mutableStateOf("1080p")
    private var mirror by mutableStateOf(true)
    private var level by mutableStateOf(false)
    private var stab by mutableStateOf(false)
    private var keep by mutableStateOf(true)
    private var scale by mutableStateOf(1f)

    private fun next(list: List<String>, now: String) = list[(list.indexOf(now) + 1) % list.size]

    private fun settings() = listOf(
        "Video" to listOf(
            Setting("Resolusi (jika didukung)", quality, null) { quality = next(listOf("720p", "1080p", "4K"), quality); apply() },
            Setting("Stabilisasi", "", stab) { stab = !stab; pro() }),
        "Komposisi" to listOf(
            Setting("Kisi (grid)", "", grid) { grid = !grid },
            Setting("Waterpas", "", level) { level = !level },
            Setting("Cermin kamera depan", "", mirror) { mirror = !mirror }),
        "Pengambilan foto" to listOf(
            Setting("Full res", "", full) { full = !full; apply() },
            Setting("Config GCam XML", "Pilih ›", null) { pick.launch(arrayOf("*/*")) }),
        "Tampilan dan simpan" to listOf(
            Setting("Skala UI", "${(scale * 100).toInt()}%", null) { scale = if (scale > 1.04f) .85f else scale + .05f },
            Setting("Ingat mode terakhir", "", keep) { keep = !keep },
            Setting("Mode lite", "", lite) { lite = !lite; apply() }))

    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (it[CAMERA] == true) start() else toast("Izin kamera dibutuhkan")
    }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        flash = prefs.getString("flash", "Mati")!!
        anim = prefs.getString("anim", "Halus")!!
        timer = prefs.getInt("timer", 0)
        liveSec = prefs.getFloat("liveSec", 3f)
        grid = prefs.getBoolean("grid", false)
        lite = prefs.getBoolean("lite", false)
        full = prefs.getBoolean("full", false)
        live = prefs.getBoolean("live", false)
        quality = prefs.getString("quality", "1080p")!!
        mirror = prefs.getBoolean("mirror", true)
        level = prefs.getBoolean("level", false)
        stab = prefs.getBoolean("stab", false)
        keep = prefs.getBoolean("keep", true)
        scale = prefs.getFloat("scale", 1f)
        if (keep) mode = prefs.getString("mode", "Foto")!!
        ask.launch(arrayOf(CAMERA, RECORD_AUDIO) + if (Build.VERSION.SDK_INT >= 33)
            arrayOf("android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VIDEO")
            else arrayOf("android.permission.READ_EXTERNAL_STORAGE"))
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()
    private val main get() = ContextCompat.getMainExecutor(this)

    private fun start() {
        cam = LifecycleCameraController(this)
        cam.bindToLifecycle(this)
        val p = ProcessCameraProvider.getInstance(this)
        p.addListener({
            val e = ExtensionsManager.getInstanceAsync(this, p.get())
            e.addListener({ ext = runCatching { e.get() }.getOrNull() }, main)
        }, main)
        apply()
        setContent {
            val d = androidx.compose.ui.platform.LocalDensity.current
            MaterialTheme(darkColorScheme(primary = Gold)) {
                CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides Density(d.density * scale, d.fontScale)) {
                    Screen()
                    if (page.isNotEmpty()) androidx.activity.compose.BackHandler { page = "" }
                    AnimatedVisibility(page == "lib", enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) { Library { page = "" } }
                    AnimatedVisibility(page == "set", enter = slideInHorizontally { it } + fadeIn(), exit = slideOutHorizontally { it } + fadeOut()) { Settings(settings()) { page = "" } }
                }
            }
        }
    }

    private fun apply() {
        stopAll()
        timerJob?.cancel(); count = 0
        var sel = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        val effect = when (mode) { "Potret" -> ExtensionMode.BOKEH; "Malam" -> ExtensionMode.NIGHT; else -> null }
        cam.setEnabledUseCases(
            if (mode in videoModes) CameraController.VIDEO_CAPTURE
            else if (live && mode == "Foto") CameraController.IMAGE_CAPTURE or CameraController.VIDEO_CAPTURE
            else CameraController.IMAGE_CAPTURE
        )
        if (effect != null && !lite) {
            val x = ext
            if (x != null && x.isExtensionAvailable(sel, effect)) sel = x.getExtensionEnabledCameraSelector(sel, effect)
            else toast("Mode $mode tidak didukung HP ini, memakai foto biasa")
        }
        cam.cameraSelector = sel
        val q = when (quality) { "720p" -> Quality.HD; "4K" -> Quality.UHD; else -> Quality.FHD }
        cam.videoCaptureQualitySelector = QualitySelector.from(q, FallbackStrategy.higherQualityOrLowerThan(q))
        cam.imageCaptureResolutionSelector = if (!full || lite) null else ResolutionSelector.Builder()
            .setAllowedResolutionMode(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE)
            .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY).build()
        zoom = 1f
        ev = 0f
        if (mode != "Pro" && mode != "XML GCam") { manual = false; focus = -1f }
        lifecycleScope.launch { delay(700); pro() }
    }

    private fun <T : Any> spec(k: CC.Key<T>): T? = cam.cameraInfo?.let { Camera2CameraInfo.from(it).getCameraCharacteristic(k) }
    private fun maxFps() = spec(CC.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.maxByOrNull { it.upper * 1000 + it.lower }

    private fun pro() {
        val control = cam.cameraControl ?: return
        val o = CaptureRequestOptions.Builder()
        val isoR = spec(CC.SENSOR_INFO_SENSITIVITY_RANGE)
        val timeR = spec(CC.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        if (manual && isoR != null && timeR != null) {
            val lo = timeR.lower.toDouble()
            val hi = minOf(timeR.upper, 500_000_000L).toDouble()
            o.setCaptureRequestOption(CR.CONTROL_AE_MODE, CR.CONTROL_AE_MODE_OFF)
            o.setCaptureRequestOption(CR.SENSOR_SENSITIVITY, (isoR.lower + iso * (isoR.upper - isoR.lower)).toInt())
            o.setCaptureRequestOption(CR.SENSOR_EXPOSURE_TIME, (lo * Math.pow(hi / lo, shut.toDouble())).toLong())
        }
        if (focus >= 0f) spec(CC.LENS_INFO_MINIMUM_FOCUS_DISTANCE)?.let {
            o.setCaptureRequestOption(CR.CONTROL_AF_MODE, CR.CONTROL_AF_MODE_OFF)
            o.setCaptureRequestOption(CR.LENS_FOCUS_DISTANCE, focus * it)
        }
        if (stab && mode in videoModes) o.setCaptureRequestOption(CR.CONTROL_VIDEO_STABILIZATION_MODE, 1)
        if (mode == "Gerak lambat") maxFps()?.let { o.setCaptureRequestOption(CR.CONTROL_AE_TARGET_FPS_RANGE, it) }
        if (mode == "Sinematik") spec(CC.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.firstOrNull { it.upper == 24 }
            ?.let { o.setCaptureRequestOption(CR.CONTROL_AE_TARGET_FPS_RANGE, it) }
        Camera2CameraControl.from(control).setCaptureRequestOptions(o.build())
    }

    private fun meta(type: String) = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "GlassCam_${System.currentTimeMillis()}")
        put(MediaStore.MediaColumns.MIME_TYPE, type)
        put(MediaStore.MediaColumns.RELATIVE_PATH, if (type.startsWith("video")) "Movies/GlassCam" else "DCIM/GlassCam")
    }

    private fun photo(done: () -> Unit = {}) {
        blink++
        if (lutOn || mode == "Xpan") return grab { b ->
            if (b != null) lifecycleScope.launch {
                runCatching { withContext(Dispatchers.Default) { save(process(b)) } }
                    .onSuccess { toast("Foto tersimpan") }.onFailure { toast("Gagal memproses foto") }
                done()
            } else done()
        }
        val out = ImageCapture.OutputFileOptions.Builder(contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, meta("image/jpeg"))
            .setMetadata(ImageCapture.Metadata().apply { isReversedHorizontal = front && mirror }).build()
        cam.takePicture(out, main, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(r: ImageCapture.OutputFileResults) { toast("Foto tersimpan"); done() }
            override fun onError(e: ImageCaptureException) { toast("Gagal memotret: ${e.message}"); done() }
        })
    }

    private fun grab(got: (Bitmap?) -> Unit) = cam.takePicture(main, object : ImageCapture.OnImageCapturedCallback() {
        override fun onCaptureSuccess(image: ImageProxy) {
            val b = runCatching {
                val raw = image.toBitmap()
                val m = Matrix().apply { postRotate(image.imageInfo.rotationDegrees.toFloat()); if (lite) postScale(.5f, .5f); if (front && mirror) postScale(-1f, 1f) }
                Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
            }.getOrNull()
            image.close()
            got(b)
        }
        override fun onError(e: ImageCaptureException) { toast("Gagal memotret"); got(null) }
    })

    private fun process(src: Bitmap): Bitmap {
        var b = src
        if (mode == "Xpan") {
            val w = b.width
            val h = minOf(b.height, w * 24 / 65)
            b = Bitmap.createBitmap(b, 0, (b.height - h) / 2, w, h)
        }
        if (!lutOn) return b
        val out = b.copy(Bitmap.Config.ARGB_8888, true)
        val t = lut
        val n = lutN
        val row = IntArray(out.width)
        for (y in 0 until out.height) {
            out.getPixels(row, 0, out.width, 0, y, out.width, 1)
            for (x in row.indices) {
                val c = row[x]
                var red = (c shr 16 and 255) / 255f
                var green = (c shr 8 and 255) / 255f
                var blue = (c and 255) / 255f
                if (t == null) { red = minOf(1f, red * 1.06f); blue *= .92f }
                else {
                    val i = 3 * ((red * (n - 1) + .5f).toInt() + n * ((green * (n - 1) + .5f).toInt() + n * (blue * (n - 1) + .5f).toInt()))
                    red = t[i].coerceIn(0f, 1f); green = t[i + 1].coerceIn(0f, 1f); blue = t[i + 2].coerceIn(0f, 1f)
                }
                row[x] = android.graphics.Color.rgb((red * 255).toInt(), (green * 255).toInt(), (blue * 255).toInt())
            }
            out.setPixels(row, 0, out.width, 0, y, out.width, 1)
        }
        return out
    }

    private fun save(b: Bitmap) {
        val u = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, meta("image/jpeg"))!!
        contentResolver.openOutputStream(u)!!.use { b.compress(Bitmap.CompressFormat.JPEG, 95, it) }
    }

    private fun panorama() {
        val sm = getSystemService(SENSOR_SERVICE) as SensorManager
        val sensor = sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) ?: return toast("HP ini tanpa giroskop")
        val strips = mutableListOf<Bitmap>()
        var last: Float? = null
        var turned = 0f
        var waiting = false
        busy = true; shots = 0
        cam.imageCaptureFlashMode = ImageCapture.FLASH_MODE_OFF
        pano = object : SensorEventListener {
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
            override fun onSensorChanged(e: SensorEvent) {
                val m = FloatArray(9); val n = FloatArray(9); val a = FloatArray(3)
                SensorManager.getRotationMatrixFromVector(m, e.values)
                SensorManager.remapCoordinateSystem(m, SensorManager.AXIS_X, SensorManager.AXIS_Z, n)
                SensorManager.getOrientation(n, a)
                val deg = Math.toDegrees(a[0].toDouble()).toFloat()
                last?.let { turned += (deg - it + 540f) % 360f - 180f }
                last = deg
                if (waiting || turned < strips.size * 30f) return
                waiting = true
                val owner = this
                grab { b ->
                    if (pano !== owner) return@grab
                    waiting = false
                    if (b == null) return@grab
                    val small = Bitmap.createScaledBitmap(b, b.width * 1200 / b.height, 1200, true)
                    val w = (small.width * .55f).toInt()
                    strips.add(Bitmap.createBitmap(small, (small.width - w) / 2, 0, w, 1200))
                    shots = strips.size
                    if (strips.size == 12) {
                        stopAll()
                        val all = Bitmap.createBitmap(w * 12, 1200, Bitmap.Config.ARGB_8888)
                        val canvas = android.graphics.Canvas(all)
                        strips.forEachIndexed { i, st -> canvas.drawBitmap(st, (i * w).toFloat(), 0f, null) }
                        save(all); toast("360° tersimpan")
                    }
                }
            }
        }
        sm.registerListener(pano, sensor, SensorManager.SENSOR_DELAY_GAME)
        toast("Putar pelan ke kanan sampai 12 foto")
    }

    private fun slow(src: Uri, factor: Int) {
        val info0 = MediaMetadataRetriever().apply { setDataSource(this@MainActivity, src) }
        val turn = info0.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toInt() ?: 0
        info0.release()
        val ex = MediaExtractor().apply { setDataSource(this@MainActivity, src, null) }
        val track = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("video") }
        ex.selectTrack(track)
        val u = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, meta("video/mp4"))!!
        contentResolver.openFileDescriptor(u, "rw")!!.use { fd ->
            val mux = MediaMuxer(fd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val out = mux.addTrack(ex.getTrackFormat(track))
            mux.setOrientationHint(turn)
            mux.start()
            val buf = java.nio.ByteBuffer.allocate(8 shl 20)
            val info = MediaCodec.BufferInfo()
            while (true) {
                val size = ex.readSampleData(buf, 0)
                if (size < 0) break
                val key = if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                info.set(0, size, ex.sampleTime * factor, key)
                mux.writeSampleData(out, buf, info)
                ex.advance()
            }
            mux.stop(); mux.release()
        }
        ex.release()
    }

    @SuppressLint("MissingPermission")
    private fun record() {
        val out = MediaStoreOutputOptions.Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(meta("video/mp4")).build()
        val slowBy = if (mode == "Gerak lambat") maxOf(2, (maxFps()?.upper ?: 30) / 30) else 1
        val mic = slowBy == 1 && ContextCompat.checkSelfPermission(this, RECORD_AUDIO) == 0
        recording = runCatching {
            cam.startRecording(out, if (mic) AudioConfig.create(true) else AudioConfig.AUDIO_DISABLED, main) {
                if (it is VideoRecordEvent.Finalize) {
                    if (it.hasError()) toast("Video gagal")
                    else if (slowBy == 1) toast("Video tersimpan")
                    else lifecycleScope.launch {
                        toast("Memproses gerak lambat…")
                        val ok = withContext(Dispatchers.IO) { runCatching { slow(it.outputResults.outputUri, slowBy) }.isSuccess }
                        toast(if (ok) "Gerak lambat tersimpan" else "Proses gagal, video asli tetap ada")
                    }
                }
            }
        }.onFailure { toast("Kamera belum siap") }.getOrNull()
    }

    private fun stopAll() {
        recording?.stop(); recording = null
        lapse?.cancel(); lapse = null
        busy = false
        pano?.let { (getSystemService(SENSOR_SERVICE) as SensorManager).unregisterListener(it) }
        pano = null
    }

    private fun shutter() {
        if (mode == "360°") return if (busy) stopAll() else panorama()
        if (mode in videoModes || mode == "Selang waktu") {
            if (busy) return stopAll()
            if (mode in videoModes) { record(); busy = recording != null }
            else {
                busy = true
                cam.imageCaptureFlashMode = ImageCapture.FLASH_MODE_OFF
                lapse = lifecycleScope.launch { while (true) { photo(); delay(3000) } }
            }
            return
        }
        if (busy) return
        busy = true
        lifecycleScope.launch {
            val soft = flash == "Sayu"
            cam.imageCaptureFlashMode = if (flash == "iPhone") ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
            if (soft) {
                cam.enableTorch(true)
                cam.cameraControl?.setExposureCompensationIndex(-2)
                delay(600)
            }
            val isLive = live && mode == "Foto"
            if (isLive) { record(); delay((liveSec * 500).toLong()) }
            photo {
                if (soft) { cam.enableTorch(false); cam.cameraControl?.setExposureCompensationIndex(ev.toInt()) }
                if (!isLive) busy = false
            }
            if (isLive) { delay((liveSec * 500).toLong()); stopAll() }
        }
    }

    private fun zoomTo(target: Float) {
        val s = cam.zoomState.value ?: return
        val end = target.coerceIn(s.minZoomRatio, s.maxZoomRatio)
        val spec: AnimationSpec<Float> = when (if (lite) "Lite" else anim) {
            "Lite" -> snap()
            "Pegas" -> spring(0.55f, 200f)
            "Sinema" -> tween(1600, easing = FastOutSlowInEasing)
            "Cepat" -> tween(180)
            else -> tween(650, easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f))
        }
        zoomJob?.cancel()
        zoomJob = lifecycleScope.launch(androidx.compose.ui.platform.AndroidUiDispatcher.Main) {
            animate(zoom, end, animationSpec = spec) { v, _ ->
                zoom = v
                cam.setZoomRatio(v.coerceIn(s.minZoomRatio, s.maxZoomRatio))
            }
        }
    }

    private fun export(name: String, body: String) {
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/GlassCam")
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: return toast("Ekspor gagal")
        contentResolver.openOutputStream(uri)?.use { it.write(body.toByteArray()) }
        toast("$name tersimpan di Download/GlassCam")
    }

    private fun xml() = export("glasscam.xml",
        "<map>\n" + mapOf("manual" to manual, "iso" to iso, "shutter" to shut, "focus" to focus, "exposure" to ev, "zoom" to zoom, "flash" to flash)
            .entries.joinToString("\n") { "  <string name=\"${it.key}\">${it.value}</string>" } + "\n</map>\n")

    private fun load(text: String) {
        if ("LUT_3D_SIZE" in text) {
            val lines = text.lines().map { it.trim() }
            val n = lines.first { it.startsWith("LUT_3D_SIZE") }.split(Regex("\\s+"))[1].toInt()
            val data = lines.filter { it.isNotEmpty() && (it[0].isDigit() || it[0] == '-' || it[0] == '.') }
                .flatMap { it.split(Regex("\\s+")) }.map { it.toFloat() }.toFloatArray()
            require(n > 1 && data.size == n * n * n * 3)
            lut = data; lutN = n; lutOn = true
            return toast("LUT aktif")
        }
        val m = Regex("name=\"(\\w+)\"(?:\\s+value=\"([^\"]*)\"|\\s*>([^<]*)<)").findAll(text)
            .associate { it.groupValues[1] to it.groupValues[2].ifEmpty { it.groupValues[3] } }
        var used = 0
        fun num(k: String, set: (Float) -> Unit) { m[k]?.toFloatOrNull()?.let { set(it); used++ } }
        num("iso") { iso = it.coerceIn(0f, 1f) }
        num("shutter") { shut = it.coerceIn(0f, 1f) }
        num("focus") { focus = it.coerceIn(-1f, 1f) }
        num("zoom") { zoomTo(it) }
        num("exposure") { ev = it; cam.cameraControl?.setExposureCompensationIndex(it.toInt()) }
        m["manual"]?.let { manual = it.toBoolean(); used++ }
        m["flash"]?.let { flash = it; used++ }
        pro()
        toast("$used pengaturan diterapkan dari ${m.size}")
    }

    private fun lut() = export("glasscam_warm.cube", buildString {
        appendLine("LUT_3D_SIZE 17")
        for (b in 0..16) for (g in 0..16) for (r in 0..16)
            appendLine("${minOf(1f, r / 16f * 1.06f)} ${g / 16f} ${b / 16f * 0.92f}")
    })

    @Composable
    private fun Icon(kind: String, on: Boolean, click: () -> Unit) {
        val turn by animateFloatAsState(if (on || (kind == "flip" && front)) 360f else 0f, if (lite) snap() else spring(.5f, 120f), label = "r")
        Canvas(Modifier.size(46.dp).graphicsLayer { rotationZ = if (kind == "flip") turn / 2 else if (kind == "menu") turn / 4 else 0f; val k = 1f + kotlin.math.sin(turn / 360f * 3.14f) * .2f; scaleX = k; scaleY = k }.glass(23).clickable(onClick = click).padding(12.dp)) {
            val w = size.width
            val c = if (on) Gold else Color.White
            val line = Stroke(w * .09f)
            fun path(vararg p: Float) = Path().apply {
                moveTo(p[0] * w, p[1] * w)
                for (i in 2 until p.size step 2) lineTo(p[i] * w, p[i + 1] * w)
            }
            when (kind) {
                "flash" -> drawPath(path(.6f,0f, .15f,.58f, .45f,.58f, .38f,1f, .85f,.4f, .55f,.4f).apply { close() }, c)
                "live" -> { drawCircle(c, w * .15f); drawCircle(c, w * .32f, style = line); drawCircle(c, w * .49f, style = Stroke(w * .05f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 5f)))) }
                "flip" -> for (a in listOf(0f, 180f)) rotate(a) {
                    drawArc(c, 200f, 130f, false, style = line)
                    drawPath(path(.95f,.08f, .93f,.34f, .68f,.28f), c, style = line)
                }
                "gallery" -> {
                    drawRoundRect(c, style = line, cornerRadius = CornerRadius(w * .2f))
                    drawCircle(c, w * .1f, Offset(w * .32f, w * .32f))
                    drawPath(path(.1f,.85f, .45f,.55f, .62f,.7f, .75f,.58f, .92f,.75f), c, style = line)
                }
                "gear" -> {
                    drawCircle(c, w * .16f, style = line)
                    for (a in 0 until 8) rotate(a * 45f) { drawLine(c, Offset(w / 2, 0f), Offset(w / 2, w * .18f), w * .13f) }
                    drawCircle(c, w * .36f, style = line)
                }
                else -> for (x in listOf(.3f, .7f)) for (y in listOf(.15f, .5f, .85f)) drawCircle(c, w * .09f, Offset(x * w, y * w))
            }
        }
    }

    @Composable
    private fun Chip(text: String, on: Boolean, click: () -> Unit) {
        val tint by animateColorAsState(if (on) Gold else Color.White, label = "c")
        val bg by animateColorAsState(if (on) Color(0x88000000) else Color.Transparent, label = "b")
        Text(text, color = tint, fontSize = 14.sp,
        modifier = Modifier.clip(CircleShape).background(bg)
            .clickable(onClick = click).animateContentSize().padding(14.dp, 9.dp))
    }

    @Composable
    private fun Options(list: List<String>, now: String, pick: (String) -> Unit) =
        Row(Modifier.horizontalScroll(rememberScrollState())) { list.forEach { Chip(it, it == now) { pick(it) } } }

    @Composable
    private fun Screen() = Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView({ PreviewView(it).apply { controller = cam } }, Modifier.fillMaxSize())
        val bar by animateDpAsState(if (mode == "Sinematik") 190.dp else if (mode == "Xpan") 250.dp else 0.dp, if (lite) snap() else spring(.8f, 150f), label = "bar")
        Box(Modifier.fillMaxWidth().height(bar).background(Color.Black))
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(bar).background(Color.Black))
        val white = remember { Animatable(0f) }
        LaunchedEffect(blink) { if (blink > 0 && !lite) { white.snapTo(.7f); white.animateTo(0f, tween(320)) } }
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = white.value }.background(Color.White))
        if (grid) Canvas(Modifier.fillMaxSize()) {
            for (i in 1..2) {
                drawLine(Color(0x66FFFFFF), Offset(size.width * i / 3, 0f), Offset(size.width * i / 3, size.height))
                drawLine(Color(0x66FFFFFF), Offset(0f, size.height * i / 3), Offset(size.width, size.height * i / 3))
            }
        }
        if (level) Level()
        if (count > 0) Text("$count", color = Color.White, fontSize = 120.sp, modifier = Modifier.align(Alignment.Center))
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().glass().padding(8.dp), Arrangement.SpaceEvenly) {
                Icon("flash", flash != "Mati") { flash = when (flash) { "Mati" -> "iPhone"; "iPhone" -> "Sayu"; else -> "Mati" }; toast("Kilat: $flash") }
                Icon("live", live) { live = !live; apply() }
                Icon("flip", false) { front = !front; apply() }
                Icon("menu", panel) { panel = !panel }
                Icon("gallery", false) { stopAll(); page = "lib" }
                Icon("gear", false) { stopAll(); page = "set" }
            }
            Spacer(Modifier.weight(1f))
            AnimatedVisibility(panel,
                enter = if (lite) EnterTransition.None else slideInVertically(spring(.7f)) { it / 2 } + fadeIn() + scaleIn(initialScale = .85f),
                exit = if (lite) ExitTransition.None else slideOutVertically { it / 2 } + fadeOut()) {
            Column(Modifier.fillMaxWidth().glass().background(Color(0x99000000)).padding(16.dp)) {
                Text("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}", color = Color.White)
                Text("Animasi zoom", color = Color.LightGray)
                Options(listOf("Halus", "Pegas", "Sinema", "Cepat"), anim) { anim = it }
                Text("Durasi foto live: ${liveSec.toInt()} detik", color = Color.LightGray)
                Slider(liveSec, { liveSec = it }, valueRange = 1f..6f, steps = 4)
                Text("Timer", color = Color.LightGray)
                Options(listOf("Mati", "3 dtk", "10 dtk"), if (timer == 0) "Mati" else "$timer dtk") {
                    timer = it.substringBefore(" ").toIntOrNull() ?: 0
                }
                Chip("Garis bantu", grid) { grid = !grid }
                Row {
                    Chip("Full res", full) { full = !full; apply() }
                    Chip("Ekspor XML", false) { xml() }
                    Chip("Ekspor LUT", false) { lut() }
                }
                Row {
                    Chip("Mode lite", lite) { lite = !lite; apply() }
                    Chip("LUT", lutOn) { lutOn = !lutOn }
                    Chip("Impor LUT/XML", false) { pick.launch(arrayOf("*/*")) }
                }
            } }
            if (mode == "360°") {
                Text("$shots / 12", color = Gold, fontSize = 22.sp)
                LinearProgressIndicator({ shots / 12f }, Modifier.fillMaxWidth())
            }
            if (mode == "XML GCam") Box(Modifier.glass()) { Chip("Pilih file XML", true) { pick.launch(arrayOf("*/*")) } }
            if (mode == "Pro") cam.cameraInfo?.exposureState?.let { s ->
                val r = s.exposureCompensationRange
                if (s.isExposureCompensationSupported) Slider(ev, { ev = it; cam.cameraControl?.setExposureCompensationIndex(it.toInt()) },
                    valueRange = r.lower.toFloat()..r.upper.toFloat())
            }
            if (mode == "Pro") Column(Modifier.fillMaxWidth().glass().padding(horizontal = 16.dp, vertical = 6.dp)) {
                Chip(if (manual) "ISO dan shutter manual" else "Eksposur otomatis", manual) { manual = !manual; pro() }
                if (manual) {
                    Text("ISO", color = Color.White); Slider(iso, { iso = it; pro() })
                    Text("Shutter", color = Color.White); Slider(shut, { shut = it; pro() })
                }
                Chip(if (focus < 0) "Fokus otomatis" else "Fokus manual", focus >= 0) { focus = if (focus < 0) 0f else -1f; pro() }
                if (focus >= 0) Slider(focus, { focus = it; pro() })
            }
            Row(Modifier.padding(8.dp).glass().padding(4.dp)) {
                listOf(1f, 2f, 3f, 5f).forEach { Chip("${it.toInt()}×", kotlin.math.abs(zoom - it) < .1f) { zoomTo(it) } }
            }
            val inner by animateDpAsState(if (busy) 34.dp else 64.dp, spring(0.6f), label = "s")
            val press = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
            val down by press.collectIsPressedAsState()
            val scale by animateFloatAsState(if (down) .86f else 1f, if (lite) snap() else spring(.4f), label = "p")
            Box(Modifier.size(80.dp).graphicsLayer { scaleX = scale; scaleY = scale }.border(4.dp, Color.White, CircleShape).clip(CircleShape).clickable(press, null) { tap() }, Alignment.Center) {
                Box(Modifier.size(inner).clip(RoundedCornerShape(if (busy) 8.dp else 32.dp))
                    .background(if (mode in videoModes || busy) Color.Red else Color.White))
            }
            Spacer(Modifier.height(12.dp))
            Box(Modifier.glass().padding(4.dp)) { Options(modes, mode) { mode = it; apply() } }
        }
    }
}

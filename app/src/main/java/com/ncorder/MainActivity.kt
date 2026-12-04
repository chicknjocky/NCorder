package com.ncorder

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Size
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class MainActivity : ComponentActivity() {
    private lateinit var gl: Renderer
    private lateinit var sp: SharedPreferences
    private val mainH = Handler(Looper.getMainLooper())
    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null

    private lateinit var viewBox: FrameLayout
    private lateinit var stageBox: FrameLayout
    private lateinit var surfaceView: SurfaceView
    private lateinit var grid: GridView
    private lateinit var shutter: ShutterView
    private lateinit var thumb: ImageView
    private lateinit var flashIcon: IconView
    private lateinit var countTv: TextView
    private lateinit var recTv: TextView
    private lateinit var shotFlash: View
    private lateinit var sheetScroll: ScrollView
    private lateinit var sheet: LinearLayout
    private var sheetKind = 0

    private var flash = false
    private var showGrid = true
    private var timerIdx = 0
    private var qIdx = -1
    private var front = false
    private var rotFix = 0
    private var effect = 0
    private var bri = 0f
    private var con = 1f
    private var sat = 1f
    private var sharp = 0f
    private val timers = intArrayOf(0, 3, 5, 10)
    private var sizes: List<Size> = emptyList()

    private var rec: Recorder? = null
    private var recStart = 0L
    private var lastUri: Uri? = null
    private var lastMime = "image/jpeg"

    private val perms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r[Manifest.permission.CAMERA] == true) startCamera()
        else Toast.makeText(this, "NCorder needs the camera permission", Toast.LENGTH_LONG).show()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun txt(s: String, size: Float = 16f, c: Int = Color.WHITE) = TextView(this).apply { text = s; textSize = size; setTextColor(c) }
    private fun lp(w: Int, h: Int, g: Int = Gravity.NO_GRAVITY) = FrameLayout.LayoutParams(w, h, g)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        sp = getSharedPreferences("ncorder", 0)
        flash = sp.getBoolean("flash", false); showGrid = sp.getBoolean("grid", true)
        timerIdx = sp.getInt("timer", 0); qIdx = sp.getInt("q", -1); front = sp.getBoolean("front", false)
        rotFix = sp.getInt("rot", 0); effect = sp.getInt("fx", 0)
        bri = sp.getFloat("bri", 0f); con = sp.getFloat("con", 1f); sat = sp.getFloat("sat", 1f); sharp = sp.getFloat("sharp", 0f)

        gl = Renderer()
        gl.onAspect = { w, h -> fitStage(w, h) }
        gl.onError = { m -> Toast.makeText(this, m, Toast.LENGTH_LONG).show() }
        applyParams()
        setContentView(buildUi())
        loadLast()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
        else perms.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
    }

    private fun buildUi(): View {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(col, lp(-1, -1))
        root.setOnApplyWindowInsetsListener { v, insets ->
            val b = WindowInsetsCompat.toWindowInsetsCompat(insets).getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(b.left, b.top, b.right, b.bottom); insets
        }

        // top bar: flash, effects, options
        val top = FrameLayout(this)
        flashIcon = IconView(this, if (flash) 0 else 1).apply { setOnClickListener { toggleFlash() } }
        top.addView(flashIcon, lp(dp(56), dp(56), Gravity.START or Gravity.CENTER_VERTICAL).apply { marginStart = dp(12) })
        top.addView(IconView(this, 2).apply { setOnClickListener { openSheet(1) } }, lp(dp(56), dp(56), Gravity.CENTER))
        top.addView(IconView(this, 3).apply { setOnClickListener { openSheet(2) } }, lp(dp(56), dp(56), Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = dp(12) })
        col.addView(top, LinearLayout.LayoutParams(-1, dp(72)))

        // viewfinder
        viewBox = FrameLayout(this)
        stageBox = FrameLayout(this)
        surfaceView = SurfaceView(this)
        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(h: SurfaceHolder) {}
            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, hh: Int) { gl.setWindow(h.surface, w, hh) }
            override fun surfaceDestroyed(h: SurfaceHolder) { gl.setWindow(null, 0, 0) }
        })
        stageBox.addView(surfaceView, lp(-1, -1))
        grid = GridView(this).apply { visibility = if (showGrid) View.VISIBLE else View.GONE }
        stageBox.addView(grid, lp(-1, -1))
        viewBox.addView(stageBox, lp(-1, -1, Gravity.CENTER))
        shotFlash = View(this).apply { setBackgroundColor(Color.WHITE); alpha = 0f }
        viewBox.addView(shotFlash, lp(-1, -1))
        countTv = txt("", 96f).apply { gravity = Gravity.CENTER; visibility = View.GONE }
        viewBox.addView(countTv, lp(-1, -1, Gravity.CENTER))
        recTv = txt("", 16f).apply { visibility = View.GONE; setPadding(dp(14), dp(6), dp(14), dp(6)); setBackgroundColor(Color.argb(140, 0, 0, 0)) }
        viewBox.addView(recTv, lp(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(10) })
        sheet = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sheetScroll = ScrollView(this).apply { setBackgroundColor(Color.argb(238, 0, 0, 0)); visibility = View.GONE; addView(sheet) }
        viewBox.addView(sheetScroll, lp(-1, dp(300), Gravity.BOTTOM))

        val zoom = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                val cam = camera ?: return true
                val z = cam.cameraInfo.zoomState.value ?: return true
                cam.cameraControl.setZoomRatio((z.zoomRatio * d.scaleFactor).coerceIn(z.minZoomRatio, z.maxZoomRatio))
                return true
            }
        })
        stageBox.setOnTouchListener { _, e ->
            if (sheetKind != 0 && e.actionMasked == MotionEvent.ACTION_DOWN) closeSheet()
            zoom.onTouchEvent(e); true
        }
        col.addView(viewBox, LinearLayout.LayoutParams(-1, 0, 1f))

        // bottom bar: last picture, shutter
        val bottom = FrameLayout(this)
        thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.rgb(54, 54, 54)) }
            clipToOutline = true
            setOnClickListener {
                lastUri?.let { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(it, lastMime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
            }
        }
        bottom.addView(thumb, lp(dp(60), dp(60), Gravity.START or Gravity.CENTER_VERTICAL).apply { marginStart = dp(50) })
        shutter = ShutterView(this).apply {
            listener = object : ShutterView.Listener {
                override fun onPhoto() { if (timers[timerIdx] > 0) countdown(timers[timerIdx]) { shoot() } else shoot() }
                override fun onStart() { startRecording() }
                override fun onStop() { stopRecording() }
            }
        }
        bottom.addView(shutter, lp(dp(96), dp(96), Gravity.CENTER))
        col.addView(bottom, LinearLayout.LayoutParams(-1, dp(170)))
        return root
    }

    // ---- camera ----
    private fun startCamera() {
        val f = ProcessCameraProvider.getInstance(this)
        f.addListener({ provider = f.get(); bind() }, ContextCompat.getMainExecutor(this))
    }

    private fun bind() {
        val p = provider ?: return
        sizes = sizesFor(front)
        if (qIdx < 0 || qIdx >= sizes.size) qIdx = max(0, sizes.indexOfFirst { min(it.width, it.height) == 1080 })
        p.unbindAll()
        val sel = CameraSelector.Builder().requireLensFacing(if (front) CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK).build()
        val rs = ResolutionSelector.Builder().apply {
            if (sizes.isNotEmpty()) setResolutionStrategy(ResolutionStrategy(sizes[qIdx], ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
        }.build()
        val preview = Preview.Builder().setResolutionSelector(rs).build()
        preview.setSurfaceProvider(ContextCompat.getMainExecutor(this)) { req ->
            val sens = camera?.cameraInfo?.sensorRotationDegrees ?: 90
            gl.configure(req.resolution.width, req.resolution.height, (sens + rotFix) % 360, front)
            req.provideSurface(gl.camSurface, ContextCompat.getMainExecutor(this)) { }
        }
        try {
            camera = p.bindToLifecycle(this, sel, preview)
            camera?.cameraControl?.enableTorch(flash && camera?.cameraInfo?.hasFlashUnit() == true)
        } catch (e: Exception) { Toast.makeText(this, "Camera error: " + e.message, Toast.LENGTH_LONG).show() }
    }

    // Resolutions this phone's camera really offers (16:9 first, then 4:3), so the quality list always matches the hardware.
    private fun sizesFor(fr: Boolean): List<Size> = try {
        val cm = getSystemService(CameraManager::class.java)
        val want = if (fr) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
        val id = cm.cameraIdList.first { cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == want }
        val map = cm.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
        fun ratio(s: Size) = max(s.width, s.height).toFloat() / min(s.width, s.height)
        val all = map.getOutputSizes(SurfaceTexture::class.java).filter {
            (abs(ratio(it) - 16f / 9) < 0.02f || abs(ratio(it) - 4f / 3) < 0.02f) && max(it.width, it.height) <= 3840 && min(it.width, it.height) >= 480
        }
        val wide = all.filter { abs(ratio(it) - 16f / 9) < 0.02f }.sortedByDescending { it.width * it.height }.take(4)
        val std = all.filter { it !in wide }.sortedByDescending { it.width * it.height }.take(4)
        wide + std
    } catch (e: Exception) { emptyList() }

    private fun label(s: Size): String {
        val lo = min(s.width, s.height)
        return if (abs(max(s.width, s.height).toFloat() / lo - 16f / 9) < 0.02f) (if (lo >= 2160) "4K · 16:9" else "${lo}p · 16:9")
        else String.format(Locale.US, "%.1f MP · 4:3", s.width * s.height / 1e6f)
    }

    private fun fitStage(w: Int, h: Int) {
        viewBox.post {
            val aw = viewBox.width; val ah = viewBox.height
            if (aw == 0 || ah == 0) return@post
            var ww = aw; var hh = (aw * h.toFloat() / w).toInt()
            if (hh > ah) { hh = ah; ww = (ah * w.toFloat() / h).toInt() }
            stageBox.layoutParams = lp(ww, hh, Gravity.CENTER)
        }
    }

    private fun applyParams() { gl.effect = effect; gl.bri = bri; gl.con = con; gl.sat = sat; gl.sharp = sharp }
    private fun save() = sp.edit().putBoolean("flash", flash).putBoolean("grid", showGrid).putInt("timer", timerIdx).putInt("q", qIdx)
        .putBoolean("front", front).putInt("rot", rotFix).putInt("fx", effect)
        .putFloat("bri", bri).putFloat("con", con).putFloat("sat", sat).putFloat("sharp", sharp).apply()

    private fun toggleFlash() {
        flash = !flash; save()
        flashIcon.kind = if (flash) 0 else 1; flashIcon.invalidate()
        camera?.cameraControl?.enableTorch(flash && camera?.cameraInfo?.hasFlashUnit() == true)
    }

    // ---- sheets: effects and options (plain black and white) ----
    private fun openSheet(kind: Int) {
        if (sheetKind == kind) { closeSheet(); return }
        val y = if (sheetKind == kind) sheetScroll.scrollY else 0
        sheetKind = kind
        sheet.removeAllViews()
        if (kind == 1) buildEffects() else buildOptions()
        sheetScroll.layoutParams = lp(-1, min(viewBox.height * 55 / 100, dp(420)), Gravity.BOTTOM)
        sheetScroll.visibility = View.VISIBLE
        sheetScroll.post { sheetScroll.scrollTo(0, y) }
    }

    private fun closeSheet() { sheetKind = 0; sheetScroll.visibility = View.GONE }

    private fun refreshSheet() {
        val y = sheetScroll.scrollY; val k = sheetKind
        sheetKind = 0; openSheet(k)
        sheetScroll.post { sheetScroll.scrollTo(0, y) }
    }

    private fun row(label: String, value: String?, on: Boolean, click: () -> Unit): View {
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(20), dp(13), dp(20), dp(13)); if (on) setBackgroundColor(Color.WHITE) }
        r.addView(txt(label, 16f, if (on) Color.BLACK else Color.WHITE), LinearLayout.LayoutParams(0, -2, 1f))
        if (value != null) r.addView(txt(value, 15f, if (on) Color.BLACK else Color.LTGRAY))
        r.setOnClickListener { click() }
        return r
    }

    private fun slider(label: String, start: Int, change: (Int) -> Unit): View {
        val l = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(20), dp(2), dp(20), dp(2)) }
        l.addView(txt(label, 14f), LinearLayout.LayoutParams(dp(96), -2))
        val white = ColorStateList.valueOf(Color.WHITE)
        val sb = SeekBar(this).apply {
            max = 100; progress = start.coerceIn(0, 100)
            progressTintList = white; thumbTintList = white; progressBackgroundTintList = ColorStateList.valueOf(Color.DKGRAY)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) { change(p); applyParams() }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) { save() }
            })
        }
        l.addView(sb, LinearLayout.LayoutParams(0, -2, 1f))
        return l
    }

    private fun buildEffects() {
        sheet.addView(slider("Brightness", (bri / 0.3f * 50 + 50).toInt()) { bri = (it - 50) / 50f * 0.3f })
        sheet.addView(slider("Contrast", ((con - 0.6f) * 100).toInt()) { con = 0.6f + it / 100f })
        sheet.addView(slider("Saturation", (sat * 50).toInt()) { sat = it / 50f })
        sheet.addView(slider("Sharpness", (sharp * 100).toInt()) { sharp = it / 100f })
        Effects.names.forEachIndexed { i, n ->
            sheet.addView(row(n, null, i == effect) { effect = i; applyParams(); save(); refreshSheet() })
        }
    }

    private fun buildOptions() {
        sheet.addView(row("Timer", if (timers[timerIdx] == 0) "Off" else "${timers[timerIdx]} s", false) { timerIdx = (timerIdx + 1) % timers.size; save(); refreshSheet() })
        sheet.addView(row("Grid", if (showGrid) "On" else "Off", false) { showGrid = !showGrid; grid.visibility = if (showGrid) View.VISIBLE else View.GONE; save(); refreshSheet() })
        sheet.addView(row("Quality", if (sizes.isEmpty()) "Auto" else label(sizes[qIdx.coerceIn(0, sizes.size - 1)]), false) {
            if (rec == null && sizes.isNotEmpty()) { qIdx = (qIdx + 1) % sizes.size; save(); bind(); refreshSheet() }
        })
        sheet.addView(row("Camera", if (front) "Front" else "Back", false) { if (rec == null) { front = !front; qIdx = -1; save(); bind(); refreshSheet() } })
        sheet.addView(row("Fix sideways picture", "$rotFix°", false) { rotFix = (rotFix + 90) % 360; save(); bind(); refreshSheet() })
    }

    // ---- photo ----
    private fun countdown(n: Int, done: () -> Unit) {
        var k = n
        countTv.visibility = View.VISIBLE
        val r = object : Runnable {
            override fun run() {
                if (k == 0) { countTv.visibility = View.GONE; done() }
                else { countTv.text = "$k"; k--; mainH.postDelayed(this, 1000) }
            }
        }
        r.run()
    }

    private fun shoot() {
        if (gl.outW == 0) { Toast.makeText(this, "Camera isn't ready yet", Toast.LENGTH_SHORT).show(); return }
        shotFlash.alpha = 0.85f; shotFlash.animate().alpha(0f).setDuration(180).start()
        gl.photo { bb, w, h -> savePhoto(bb, w, h) }
    }

    private fun savePhoto(bb: ByteBuffer, w: Int, h: Int) {
        Thread {
            try {
                bb.rewind()
                val raw = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                raw.copyPixelsFromBuffer(bb)
                val bmp = Bitmap.createBitmap(raw, 0, 0, w, h, Matrix().apply { preScale(1f, -1f) }, false)
                val v = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "NCorder_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".jpg")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/NCorder")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v)!!
                contentResolver.openOutputStream(uri)!!.use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
                v.clear(); v.put(MediaStore.Images.Media.IS_PENDING, 0)
                contentResolver.update(uri, v, null, null)
                mainH.post { setThumb(uri, "image/jpeg") }
            } catch (e: Exception) { mainH.post { Toast.makeText(this, "Couldn't save the photo", Toast.LENGTH_SHORT).show() } }
        }.start()
    }

    // ---- video ----
    private fun startRecording() {
        if (rec != null) return
        if (gl.outW == 0) { Toast.makeText(this, "Camera isn't ready yet", Toast.LENGTH_SHORT).show(); return }
        closeSheet()
        val (ew, eh) = Recorder.fit(gl.outW, gl.outH)
        val audio = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val r = try { Recorder(this, ew, eh, audio) } catch (e: Exception) {
            Toast.makeText(this, "Can't record here: " + e.message, Toast.LENGTH_LONG).show(); return
        }
        rec = r; recStart = SystemClock.elapsedRealtime()
        r.begin(); gl.startRecord(r)
        shutter.recording = true
        recTv.visibility = View.VISIBLE; recTick.run()
    }

    private val recTick = object : Runnable {
        override fun run() {
            if (rec == null) return
            val s = (SystemClock.elapsedRealtime() - recStart) / 1000
            recTv.text = String.format(Locale.US, "●  %02d:%02d", s / 60, s % 60)
            mainH.postDelayed(this, 500)
        }
    }

    private fun stopRecording() {
        val r = rec ?: return
        rec = null
        shutter.recording = false
        recTv.visibility = View.GONE
        gl.stopRecord {
            r.finish { uri ->
                mainH.post {
                    if (uri != null) setThumb(uri, "video/mp4")
                    else Toast.makeText(this, "That recording was too short to save", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    // ---- last picture ----
    private fun setThumb(uri: Uri, mime: String) {
        lastUri = uri; lastMime = mime
        Thread {
            try {
                val b = contentResolver.loadThumbnail(uri, Size(256, 256), null)
                mainH.post { thumb.setImageBitmap(b) }
            } catch (e: Exception) { }
        }.start()
    }

    private fun loadLast() {
        Thread {
            var best: Pair<Uri, Long>? = null
            fun q(base: Uri, path: String) {
                try {
                    contentResolver.query(
                        base, arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATE_ADDED),
                        MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?", arrayOf("$path%"),
                        MediaStore.MediaColumns.DATE_ADDED + " DESC"
                    )?.use { c ->
                        if (c.moveToFirst()) {
                            val t = c.getLong(1)
                            val b = best
                            if (b == null || t > b.second) best = Pair(ContentUris.withAppendedId(base, c.getLong(0)), t)
                        }
                    }
                } catch (e: Exception) { }
            }
            q(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "Pictures/NCorder")
            q(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "Movies/NCorder")
            best?.let { b -> mainH.post { setThumb(b.first, if (b.first.toString().contains("/video/")) "video/mp4" else "image/jpeg") } }
        }.start()
    }

    override fun onPause() {
        stopRecording(); closeSheet()
        super.onPause()
    }

    override fun onDestroy() {
        gl.release()
        super.onDestroy()
    }
}

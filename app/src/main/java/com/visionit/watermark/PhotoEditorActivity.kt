package com.visionit.watermark

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.text.Editable
import android.text.TextWatcher
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import java.io.ByteArrayOutputStream
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.visionit.watermark.databinding.ActivityPhotoEditorBinding
import com.visionit.watermark.model.RemovalMode
import com.visionit.watermark.ui.DetectedTextOverlayView
import com.visionit.watermark.util.ColorPickerDialogHelper
import com.visionit.watermark.util.GalleryHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class PhotoEditorActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PHOTO_URI = "extra_photo_uri"
        const val EXTRA_INITIAL_MODE = "extra_initial_mode"
        private const val MAX_BOXES = 3
    }

    private lateinit var binding: ActivityPhotoEditorBinding
    private var currentBitmap: Bitmap? = null
    private val bitmapUndoStack = ArrayDeque<Bitmap>()
    private var currentMode = RemovalMode.SMART_ERASE
    private var isEditTextMode = false
    private var specialPhotoTool: String? = null
    private var photoFlipH = true
    private var photoFlipV = false
    private var photoFlipOriginal = false
    private var photoCompressQuality = 65
    private var photoWmTypeface: Typeface = Typeface.DEFAULT_BOLD
    private var photoWmColor: Int = Color.WHITE
    private var photoWmLogo: Bitmap? = null

    private val pickPhotoLogoLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            lifecycleScope.launch {
                val bmp = withContext(Dispatchers.IO) {
                    try { contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } } catch (_: Exception) { null }
                }
                if (bmp != null) {
                    photoWmLogo = bmp
                    binding.photoOverlay.previewLogoBitmap = bmp
                    binding.btnPhotoPickLogo.text = "Clear Logo"
                }
            }
        }
    }
    private val textRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPhotoEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val uriStr = intent.getStringExtra(EXTRA_PHOTO_URI)
        if (uriStr.isNullOrBlank()) {
            finish()
            return
        }

        setupControls()
        when (intent.getStringExtra(EXTRA_INITIAL_MODE)) {
            "EDIT_TEXT" -> enterEditTextMode()
            "FLIP" -> enterSpecialPhotoTool("FLIP")
            "COMPRESS" -> enterSpecialPhotoTool("COMPRESS")
            "ADD_TEXT" -> enterSpecialPhotoTool("ADD_TEXT")
        }
        loadPhoto(Uri.parse(uriStr))
    }

    private fun setupControls() {
        binding.btnBack.setOnClickListener { finish() }

        binding.photoOverlay.onBoxesChanged = {
            binding.tvAreaCount.text = "${binding.photoOverlay.getBoxes().size}/$MAX_BOXES"
        }

        binding.textOverlay.onTextBlockTapped = { item ->
            showReplaceTextDialog(item.text, item.box)
        }

        binding.btnAddArea.setOnClickListener {
            if (isEditTextMode) {
                // Step 1: Show draggable box over any text; Step 2: Tap again to replace text inside box
                if (binding.photoOverlay.visibility != View.VISIBLE) {
                    binding.photoOverlay.visibility = View.VISIBLE
                    binding.textOverlay.visibility = View.GONE
                    binding.btnAddArea.text = "Replace Box"
                    binding.tvEditTextHint.text = "Place box over any text, then tap 'Replace Box'"
                } else {
                    val bmp = currentBitmap ?: return@setOnClickListener
                    val boxes = binding.photoOverlay.computePixelBoxes(bmp.width, bmp.height)
                    if (boxes.isNotEmpty()) {
                        val b = boxes.first()
                        showReplaceTextDialog("", Rect(b.x, b.y, b.x + b.w, b.y + b.h))
                    }
                }
                return@setOnClickListener
            }
            if (currentMode == RemovalMode.CROP) {
                Toast.makeText(this, "Crop mode uses 1 frame", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (binding.photoOverlay.getBoxes().size >= MAX_BOXES) {
                Toast.makeText(this, "Maximum $MAX_BOXES areas allowed", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            binding.photoOverlay.addDefaultBox()
        }

        binding.btnDeleteBox.setOnClickListener {
            binding.photoOverlay.removeBoxAt(binding.photoOverlay.selectedBoxIndex)
        }

        binding.btnUndo.setOnClickListener {
            if (bitmapUndoStack.isNotEmpty()) {
                currentBitmap = bitmapUndoStack.removeLast()
                binding.ivPhotoPreview.setImageBitmap(currentBitmap)
                currentBitmap?.let { bmp ->
                    binding.photoOverlay.setVideoDimensions(bmp.width, bmp.height)
                    binding.textOverlay.setImageSize(bmp.width, bmp.height)
                    binding.tvPhotoMeta.text = "${bmp.width}×${bmp.height}"
                    if (isEditTextMode) scanTextInPhoto(bmp)
                }
            } else if (!binding.photoOverlay.undo()) {
                Toast.makeText(this, "Nothing to undo", Toast.LENGTH_SHORT).show()
            }
        }

        binding.chipSmartErase.setOnClickListener { selectBoxMode(RemovalMode.SMART_ERASE) }
        binding.chipEditText.setOnClickListener { enterEditTextMode() }
        binding.chipBlur.setOnClickListener { selectBoxMode(RemovalMode.BLUR) }
        binding.chipCrop.setOnClickListener { selectBoxMode(RemovalMode.CROP) }

        binding.btnApplyErase.setOnClickListener {
            if (isEditTextMode) {
                // Re-scan text on photo
                currentBitmap?.let { scanTextInPhoto(it) }
            } else {
                applyPhotoEdit()
            }
        }

        // Photo Flip buttons
        binding.btnPhotoFlipH.setOnClickListener {
            photoFlipOriginal = false
            photoFlipH = !photoFlipH
            if (!photoFlipH && !photoFlipV) photoFlipH = true
            updatePhotoFlipPreview()
        }
        binding.btnPhotoFlipV.setOnClickListener {
            photoFlipOriginal = false
            photoFlipV = !photoFlipV
            if (!photoFlipH && !photoFlipV) photoFlipV = true
            updatePhotoFlipPreview()
        }
        binding.btnPhotoFlipOrig.setOnClickListener {
            photoFlipOriginal = !photoFlipOriginal
            updatePhotoFlipPreview()
        }

        // Photo Compress buttons
        binding.btnPhotoCompHigh.setOnClickListener { photoCompressQuality = 85; updatePhotoCompressUi() }
        binding.btnPhotoCompMed.setOnClickListener { photoCompressQuality = 65; updatePhotoCompressUi() }
        binding.btnPhotoCompLow.setOnClickListener { photoCompressQuality = 40; updatePhotoCompressUi() }

        // Photo Add Text / Logo controls
        binding.etPhotoWmText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                binding.photoOverlay.previewText = s?.toString().orEmpty()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        binding.btnPhotoPickLogo.setOnClickListener {
            if (photoWmLogo != null) {
                photoWmLogo = null
                binding.photoOverlay.previewLogoBitmap = null
                binding.btnPhotoPickLogo.text = "+ Logo"
            } else {
                pickPhotoLogoLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
        }
        binding.pFontHindBold.setOnClickListener { selectPhotoFont("HIND_BOLD") }
        binding.pFontHindSemi.setOnClickListener { selectPhotoFont("HIND_SEMI") }
        binding.pFontSans.setOnClickListener { selectPhotoFont("ENG_SANS") }
        binding.pFontSerif.setOnClickListener { selectPhotoFont("ENG_SERIF") }
        binding.pFontItalic.setOnClickListener { selectPhotoFont("ENG_ITALIC") }
        binding.pFontImpact.setOnClickListener { selectPhotoFont("ENG_CONDENSED") }
        binding.pFontMono.setOnClickListener { selectPhotoFont("ENG_MONO") }

        binding.pColorWhite.setOnClickListener { selectPhotoColor(Color.WHITE) }
        binding.pColorYellow.setOnClickListener { selectPhotoColor(Color.parseColor("#FFD600")) }
        binding.pColorCyan.setOnClickListener { selectPhotoColor(Color.parseColor("#00E5FF")) }
        binding.pColorRed.setOnClickListener { selectPhotoColor(Color.parseColor("#FF5C72")) }
        binding.pColorBlack.setOnClickListener { selectPhotoColor(Color.BLACK) }
        binding.pColorCustom.setOnClickListener {
            ColorPickerDialogHelper.show(this, photoWmColor) { picked ->
                selectPhotoColor(picked)
            }
        }

        binding.btnSavePhoto.setOnClickListener {
            val srcBmp = currentBitmap ?: return@setOnClickListener
            lifecycleScope.launch {
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val finalBmp = withContext(Dispatchers.Default) {
                    when (specialPhotoTool) {
                        "FLIP" -> {
                            val m = Matrix().apply {
                                postScale(if (photoFlipH) -1f else 1f, if (photoFlipV) -1f else 1f)
                            }
                            Bitmap.createBitmap(srcBmp, 0, 0, srcBmp.width, srcBmp.height, m, true)
                        }
                        "ADD_TEXT" -> bakeWatermarkOnPhoto(srcBmp)
                        else -> srcBmp
                    }
                }
                val quality = if (specialPhotoTool == "COMPRESS") photoCompressQuality else 96
                val uri = withContext(Dispatchers.IO) {
                    GalleryHelper.savePhotoToGallery(this@PhotoEditorActivity, finalBmp, "WatermarkRemover_$stamp.jpg", quality)
                }
                if (uri != null) {
                    Toast.makeText(this@PhotoEditorActivity, "Saved to Gallery!", Toast.LENGTH_SHORT).show()
                    finish()
                } else {
                    Toast.makeText(this@PhotoEditorActivity, "Could not save photo", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun enterSpecialPhotoTool(tool: String) {
        specialPhotoTool = tool
        binding.photoModeChipsRow.visibility = View.GONE
        binding.photoBottomControls.visibility = View.GONE
        binding.textOverlay.visibility = View.GONE
        binding.tvEditTextHint.visibility = View.GONE

        when (tool) {
            "FLIP" -> {
                binding.tvPhotoTitle.text = "Flip Photo"
                binding.photoOverlay.visibility = View.GONE
                binding.photoFlipPanel.visibility = View.VISIBLE
                updatePhotoFlipPreview()
            }
            "COMPRESS" -> {
                binding.tvPhotoTitle.text = "Compress Photo"
                binding.photoOverlay.visibility = View.GONE
                binding.photoCompressPanel.visibility = View.VISIBLE
                updatePhotoCompressUi()
            }
            "ADD_TEXT" -> {
                binding.tvPhotoTitle.text = "Add Text / Logo"
                binding.photoOverlay.visibility = View.VISIBLE
                binding.photoOverlay.isAddOverlayMode = true
                binding.photoAddTextPanel.visibility = View.VISIBLE
                selectPhotoFont("HIND_BOLD")
                selectPhotoColor(Color.WHITE)
                binding.photoOverlay.previewText = binding.etPhotoWmText.text?.toString().orEmpty()
            }
        }
    }

    private fun updatePhotoFlipPreview() {
        binding.ivPhotoPreview.scaleX = if (!photoFlipOriginal && photoFlipH) -1f else 1f
        binding.ivPhotoPreview.scaleY = if (!photoFlipOriginal && photoFlipV) -1f else 1f
        styleModeChip(binding.btnPhotoFlipH, !photoFlipOriginal && photoFlipH)
        styleModeChip(binding.btnPhotoFlipV, !photoFlipOriginal && photoFlipV)
        styleModeChip(binding.btnPhotoFlipOrig, photoFlipOriginal)
    }

    private fun updatePhotoCompressUi() {
        styleModeChip(binding.btnPhotoCompHigh, photoCompressQuality == 85)
        styleModeChip(binding.btnPhotoCompMed, photoCompressQuality == 65)
        styleModeChip(binding.btnPhotoCompLow, photoCompressQuality == 40)
        val bmp = currentBitmap ?: return
        lifecycleScope.launch {
            val kb = withContext(Dispatchers.Default) {
                val baos = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, photoCompressQuality, baos)
                baos.size() / 1024
            }
            binding.tvPhotoCompInfo.text = "Estimated size: ${kb} KB (Quality $photoCompressQuality%)"
        }
    }

    private fun selectPhotoFont(key: String) {
        photoWmTypeface = try {
            when (key) {
                "HIND_BOLD" -> Typeface.createFromAsset(assets, "fonts/HindSiliguri-Bold.ttf")
                "HIND_SEMI" -> Typeface.createFromAsset(assets, "fonts/HindSiliguri-SemiBold.ttf")
                "ENG_SANS" -> Typeface.createFromAsset(assets, "fonts/eng_sans_bold.ttf")
                "ENG_SERIF" -> Typeface.createFromAsset(assets, "fonts/eng_serif_bold.ttf")
                "ENG_ITALIC" -> Typeface.createFromAsset(assets, "fonts/eng_italic_bold.ttf")
                "ENG_CONDENSED" -> Typeface.createFromAsset(assets, "fonts/eng_condensed_bold.ttf")
                "ENG_MONO" -> Typeface.createFromAsset(assets, "fonts/eng_mono_bold.ttf")
                else -> Typeface.DEFAULT_BOLD
            }
        } catch (_: Exception) { Typeface.DEFAULT_BOLD }
        binding.photoOverlay.previewTypeface = photoWmTypeface
        styleModeChip(binding.pFontHindBold, key == "HIND_BOLD")
        styleModeChip(binding.pFontHindSemi, key == "HIND_SEMI")
        styleModeChip(binding.pFontSans, key == "ENG_SANS")
        styleModeChip(binding.pFontSerif, key == "ENG_SERIF")
        styleModeChip(binding.pFontItalic, key == "ENG_ITALIC")
        styleModeChip(binding.pFontImpact, key == "ENG_CONDENSED")
        styleModeChip(binding.pFontMono, key == "ENG_MONO")
    }

    private fun selectPhotoColor(color: Int) {
        photoWmColor = color
        binding.photoOverlay.previewTextColor = color
        styleModeChip(binding.pColorWhite, color == Color.WHITE)
        styleModeChip(binding.pColorYellow, color == Color.parseColor("#FFD600"))
        styleModeChip(binding.pColorCyan, color == Color.parseColor("#00E5FF"))
        styleModeChip(binding.pColorRed, color == Color.parseColor("#FF5C72"))
        styleModeChip(binding.pColorBlack, color == Color.BLACK)
        if (color != Color.parseColor("#FFD600")) binding.pColorYellow.setTextColor(Color.parseColor("#FFD600"))
        if (color != Color.parseColor("#00E5FF")) binding.pColorCyan.setTextColor(Color.parseColor("#00E5FF"))
        if (color != Color.parseColor("#FF5C72")) binding.pColorRed.setTextColor(Color.parseColor("#FF5C72"))
    }

    private fun bakeWatermarkOnPhoto(src: Bitmap): Bitmap {
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val boxes = binding.photoOverlay.computePixelBoxes(out.width, out.height)
        if (boxes.isEmpty()) return out
        val b = boxes.first()
        val canvas = Canvas(out)
        val logo = photoWmLogo
        if (logo != null && !logo.isRecycled) {
            val dst = Rect(b.x, b.y, b.x + b.w, b.y + b.h)
            canvas.drawBitmap(logo, null, dst, Paint(Paint.FILTER_BITMAP_FLAG))
        } else {
            val text = binding.etPhotoWmText.text?.toString()?.trim().orEmpty()
            if (text.isNotBlank()) {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = photoWmColor
                    typeface = photoWmTypeface
                    textAlign = Paint.Align.CENTER
                                    }
                var sz = (b.h * 0.62f).coerceAtLeast(20f)
                paint.textSize = sz
                val measured = paint.measureText(text)
                if (measured > b.w - 16f && measured > 0f) {
                    sz *= ((b.w - 16f) / measured)
                    paint.textSize = sz.coerceAtLeast(14f)
                }
                val fm = paint.fontMetrics
                val baseY = b.y + b.h / 2f - (fm.ascent + fm.descent) / 2f
                canvas.drawText(text, b.x + b.w / 2f, baseY, paint)
            }
        }
        return out
    }

    private fun styleModeChip(tv: TextView, active: Boolean) {
        tv.setBackgroundResource(if (active) R.drawable.bg_chip_selected else R.drawable.bg_chip_unselected)
        tv.setTextColor(if (active) Color.parseColor("#04101D") else androidx.core.content.ContextCompat.getColor(this, R.color.text_primary))
    }

    private fun selectBoxMode(mode: RemovalMode) {
        isEditTextMode = false
        currentMode = mode
        binding.photoOverlay.mode = mode
        binding.photoOverlay.visibility = View.VISIBLE
        binding.textOverlay.visibility = View.GONE
        binding.tvEditTextHint.visibility = View.GONE
        binding.btnDeleteBox.visibility = View.VISIBLE
        binding.tvAreaCount.visibility = View.VISIBLE
        binding.btnAddArea.text = getString(R.string.add_area)
        binding.btnApplyErase.text = if (mode == RemovalMode.CROP) "Crop Now" else "Erase Now"

        styleModeChip(binding.chipSmartErase, mode == RemovalMode.SMART_ERASE)
        styleModeChip(binding.chipEditText, false)
        styleModeChip(binding.chipBlur, mode == RemovalMode.BLUR)
        styleModeChip(binding.chipCrop, mode == RemovalMode.CROP)
    }

    private fun enterEditTextMode() {
        isEditTextMode = true
        binding.photoOverlay.visibility = View.GONE
        binding.textOverlay.visibility = View.VISIBLE
        binding.tvEditTextHint.visibility = View.VISIBLE
        binding.tvEditTextHint.text = "Scanning text on photo…"
        binding.btnDeleteBox.visibility = View.GONE
        binding.tvAreaCount.visibility = View.GONE
        binding.btnAddArea.text = "Manual Box"
        binding.btnApplyErase.text = "Re-Scan"

        styleModeChip(binding.chipSmartErase, false)
        styleModeChip(binding.chipEditText, true)
        styleModeChip(binding.chipBlur, false)
        styleModeChip(binding.chipCrop, false)

        currentBitmap?.let { scanTextInPhoto(it) }
    }

    private fun scanTextInPhoto(bmp: Bitmap) {
        binding.textOverlay.setImageSize(bmp.width, bmp.height)
        val image = InputImage.fromBitmap(bmp, 0)
        textRecognizer.process(image)
            .addOnSuccessListener { visionText ->
                val detected = mutableListOf<DetectedTextOverlayView.TextBlockItem>()
                for (block in visionText.textBlocks) {
                    for (line in block.lines) {
                        val box = line.boundingBox
                        if (box != null && line.text.isNotBlank()) {
                            detected.add(DetectedTextOverlayView.TextBlockItem(line.text, box))
                        }
                    }
                }
                // Also run fast offline stroke-density detector so Bangla / non-Latin lines get clickable boxes too!
                lifecycleScope.launch {
                    val extraBoxes = withContext(Dispatchers.Default) {
                        detectNonLatinTextLines(bmp, detected.map { it.box })
                    }
                    extraBoxes.forEach { b ->
                        detected.add(DetectedTextOverlayView.TextBlockItem("", b))
                    }
                    binding.textOverlay.setDetectedTexts(detected)
                    binding.tvEditTextHint.text = if (detected.isEmpty()) {
                        "Tap 'Manual Box' to select & edit any text"
                    } else {
                        "Found ${detected.size} text lines (Bangla & English) — tap any box to edit"
                    }
                }
            }
            .addOnFailureListener {
                binding.tvEditTextHint.text = "Tap 'Manual Box' to select & replace text"
            }
    }

    private data class InkMetrics(
        val top: Int,
        val bottom: Int,
        val left: Int,
        val right: Int,
        val valid: Boolean
    )

    /**
     * Document-aware offline text-line detector for Bengali & English text lines.
     * Suppresses long horizontal/vertical table borders before dilation and splits stacked
     * rows at whitespace valleys so table cells and adjacent rows never merge together.
     */
    private fun detectNonLatinTextLines(bmp: Bitmap, existingBoxes: List<Rect>): List<Rect> {
        val targetW = bmp.width.coerceAtMost(720).coerceAtLeast(160)
        val scale = bmp.width.toFloat() / targetW.toFloat()
        val targetH = (bmp.height / scale).toInt().coerceAtLeast(1)
        val small = Bitmap.createScaledBitmap(bmp, targetW, targetH, true)

        val pixels = IntArray(targetW * targetH)
        small.getPixels(pixels, 0, targetW, 0, 0, targetW, targetH)
        if (small != bmp) small.recycle()

        // 1. Luminance + integral image for lighting-invariant local ink contrast
        val lum = IntArray(targetW * targetH)
        val stride = targetW + 1
        val integral = LongArray(stride * (targetH + 1))
        for (y in 0 until targetH) {
            var rowSum = 0L
            val rowOff = y * targetW
            val intRow = (y + 1) * stride
            val prevIntRow = y * stride
            for (x in 0 until targetW) {
                val p = pixels[rowOff + x]
                val l = (Color.red(p) * 30 + Color.green(p) * 59 + Color.blue(p) * 11) / 100
                lum[rowOff + x] = l
                rowSum += l
                integral[intRow + x + 1] = integral[prevIntRow + x + 1] + rowSum
            }
        }

        val winR = 12
        val inkMask = BooleanArray(targetW * targetH)
        for (y in 0 until targetH) {
            val y1 = (y - winR).coerceAtLeast(0)
            val y2 = (y + winR).coerceAtMost(targetH - 1)
            val rowOff = y * targetW
            for (x in 0 until targetW) {
                val x1 = (x - winR).coerceAtLeast(0)
                val x2 = (x + winR).coerceAtMost(targetW - 1)
                val area = (x2 - x1 + 1) * (y2 - y1 + 1)
                val sum = integral[(y2 + 1) * stride + (x2 + 1)] -
                    integral[y1 * stride + (x2 + 1)] -
                    integral[(y2 + 1) * stride + x1] +
                    integral[y1 * stride + x1]
                val localMean = (sum / area).toInt()
                if (kotlin.math.abs(lum[rowOff + x] - localMean) > 18) {
                    inkMask[rowOff + x] = true
                }
            }
        }

        // 2. Detect & suppress long straight table grid lines (horizontal & vertical)
        val isHorizLine = BooleanArray(targetW * targetH)
        val minHorizRun = (targetW * 0.11f).toInt().coerceAtLeast(42)
        for (y in 0 until targetH) {
            val rowOff = y * targetW
            var x = 0
            while (x < targetW) {
                if (!inkMask[rowOff + x]) { x++; continue }
                val startX = x
                var gaps = 0
                while (x < targetW) {
                    if (inkMask[rowOff + x]) {
                        gaps = 0
                    } else {
                        gaps++
                        if (gaps > 1) break
                    }
                    x++
                }
                val endX = (x - gaps - 1).coerceAtLeast(startX)
                if (endX - startX + 1 >= minHorizRun) {
                    for (nx in startX..endX) {
                        isHorizLine[rowOff + nx] = true
                        if (y > 0) isHorizLine[(y - 1) * targetW + nx] = true
                        if (y + 1 < targetH) isHorizLine[(y + 1) * targetW + nx] = true
                    }
                }
            }
        }

        val isVertLine = BooleanArray(targetW * targetH)
        val minVertRun = (targetH * 0.04f).toInt().coerceAtLeast(24)
        for (x in 0 until targetW) {
            var y = 0
            while (y < targetH) {
                if (!inkMask[y * targetW + x]) { y++; continue }
                val startY = y
                var gaps = 0
                while (y < targetH) {
                    if (inkMask[y * targetW + x]) {
                        gaps = 0
                    } else {
                        gaps++
                        if (gaps > 1) break
                    }
                    y++
                }
                val endY = (y - gaps - 1).coerceAtLeast(startY)
                if (endY - startY + 1 >= minVertRun) {
                    for (ny in startY..endY) {
                        isVertLine[ny * targetW + x] = true
                        if (x > 0) isVertLine[ny * targetW + (x - 1)] = true
                        if (x + 1 < targetW) isVertLine[ny * targetW + (x + 1)] = true
                    }
                }
            }
        }

        // 3. Horizontal stroke edge map excluding table lines
        val edge = BooleanArray(targetW * targetH)
        for (y in 1 until targetH - 1) {
            val rowOff = y * targetW
            for (x in 1 until targetW - 1) {
                val idx = rowOff + x
                if (isHorizLine[idx] || isVertLine[idx]) continue
                if ((inkMask[idx] || inkMask[idx - 1]) && kotlin.math.abs(lum[idx] - lum[idx - 1]) > 18) {
                    edge[idx] = true
                }
            }
        }

        // 4. Barrier-aware horizontal dilation (never crosses vertical table borders!)
        val dilateR = (targetW / 145).coerceIn(2, 5)
        val dilated = BooleanArray(targetW * targetH)
        for (y in 1 until targetH - 1) {
            val rowOff = y * targetW
            for (x in 1 until targetW - 1) {
                if (!edge[rowOff + x]) continue
                dilated[rowOff + x] = true
                for (dx in 1..dilateR) {
                    val nx = x - dx
                    if (nx < 0 || isVertLine[rowOff + nx] || isHorizLine[rowOff + nx]) break
                    dilated[rowOff + nx] = true
                }
                for (dx in 1..dilateR) {
                    val nx = x + dx
                    if (nx >= targetW || isVertLine[rowOff + nx] || isHorizLine[rowOff + nx]) break
                    dilated[rowOff + nx] = true
                }
            }
        }

        // 5. Connected components + vertical valley splitting so stacked rows stay separate
        val visited = BooleanArray(targetW * targetH)
        val results = mutableListOf<Rect>()
        val queue = IntArray(targetW * targetH)
        val maxLineH = (targetH / 9).coerceAtLeast(32)

        for (y in 2 until targetH - 2) {
            for (x in 2 until targetW - 2) {
                val startIdx = y * targetW + x
                if (!dilated[startIdx] || visited[startIdx]) continue

                var head = 0
                var tail = 0
                queue[tail++] = startIdx
                visited[startIdx] = true

                var minX = x; var maxX = x; var minY = y; var maxY = y
                while (head < tail) {
                    val cur = queue[head++]
                    val cy = cur / targetW
                    val cx = cur % targetW
                    if (cx < minX) minX = cx
                    if (cx > maxX) maxX = cx
                    if (cy < minY) minY = cy
                    if (cy > maxY) maxY = cy

                    val neighbors = intArrayOf(cur - 1, cur + 1, cur - targetW, cur + targetW)
                    for (nb in neighbors) {
                        if (nb in dilated.indices && dilated[nb] && !visited[nb]) {
                            visited[nb] = true
                            queue[tail++] = nb
                        }
                    }
                }

                val compH = maxY - minY + 1
                if (compH < 5) continue

                // Horizontal projection of edge pixels inside component to split touching lines
                val rowEdges = IntArray(compH)
                var peakRow = 0
                for (ry in minY..maxY) {
                    var cnt = 0
                    val rowOff = ry * targetW
                    for (rx in minX..maxX) {
                        if (edge[rowOff + rx]) cnt++
                    }
                    rowEdges[ry - minY] = cnt
                    if (cnt > peakRow) peakRow = cnt
                }
                if (peakRow < 2) continue

                val valleyThresh = (peakRow * 0.14f).toInt()
                var segStart = -1
                for (r in 0..compH) {
                    val active = r < compH && rowEdges[r] > valleyThresh
                    if (active && segStart == -1) {
                        segStart = r
                    } else if (!active && segStart != -1) {
                        val sTop = minY + segStart
                        val sBot = minY + r - 1
                        segStart = -1

                        var segMinX = maxX; var segMaxX = minX; var segEdgeCnt = 0
                        for (ry in sTop..sBot) {
                            val rowOff = ry * targetW
                            for (rx in minX..maxX) {
                                if (edge[rowOff + rx]) {
                                    segEdgeCnt++
                                    if (rx < segMinX) segMinX = rx
                                    if (rx > segMaxX) segMaxX = rx
                                }
                            }
                        }
                        val bw = segMaxX - segMinX + 1
                        val bh = sBot - sTop + 1
                        val aspect = bw.toFloat() / bh.toFloat().coerceAtLeast(1f)
                        val density = segEdgeCnt.toFloat() / (bw * bh).toFloat().coerceAtLeast(1f)

                        if (bw in 12..(targetW - 12) && bh in 5..maxLineH && aspect >= 1.15f && density >= 0.05f) {
                            val fullRect = Rect(
                                (segMinX * scale).toInt().coerceAtLeast(0),
                                (sTop * scale).toInt().coerceAtLeast(0),
                                ((segMaxX + 1) * scale).toInt().coerceAtMost(bmp.width - 1),
                                ((sBot + 1) * scale).toInt().coerceAtMost(bmp.height - 1)
                            )
                            val overlaps = (existingBoxes + results).any { ex ->
                                val ix1 = maxOf(ex.left, fullRect.left)
                                val iy1 = maxOf(ex.top, fullRect.top)
                                val ix2 = minOf(ex.right, fullRect.right)
                                val iy2 = minOf(ex.bottom, fullRect.bottom)
                                if (ix2 <= ix1 || iy2 <= iy1) false
                                else {
                                    val inter = (ix2 - ix1) * (iy2 - iy1)
                                    val areaA = (fullRect.width() * fullRect.height()).coerceAtLeast(1)
                                    val areaB = (ex.width() * ex.height()).coerceAtLeast(1)
                                    inter > minOf(areaA, areaB) * 0.30f
                                }
                            }
                            if (!overlaps) results.add(fullRect)
                        }
                    }
                }
            }
        }
        return results
            .sortedWith(compareBy<Rect>({ it.top / 20 }, { it.left }))
            .take(80)
    }

    private fun showReplaceTextDialog(initialText: String, targetBox: Rect) {
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val textPrimary = ContextCompat.getColor(this, R.color.text_primary)
        val textSecondary = ContextCompat.getColor(this, R.color.text_secondary)
        val accentColor = ContextCompat.getColor(this, R.color.cyan_accent)
        val pillFill = ContextCompat.getColor(this, R.color.pill_fill)
        val pillStroke = ContextCompat.getColor(this, R.color.pill_stroke)
        val accentTint = ColorStateList.valueOf(accentColor)

        val scrollView = ScrollView(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(8))
        }
        scrollView.addView(container)

        val input = EditText(this).apply {
            setText(initialText)
            setSelection(initialText.length)
            hint = "Enter new text (leave empty to erase)"
            setTextColor(textPrimary)
            setHintTextColor(textSecondary)
            textSize = 15f
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = 10 * density
                setColor(pillFill)
                setStroke(dp(1), pillStroke)
            }
        }
        container.addView(input)

        // Text Size Slider (60% - 150%, default 100%)
        var sizePercent = 100
        val sizeHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
        }
        val tvSizeLabel = TextView(this).apply {
            text = "Text Size"
            textSize = 13f
            setTextColor(textSecondary)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val tvSizeValue = TextView(this).apply {
            text = "100%"
            textSize = 13f
            setTextColor(accentColor)
            setTypeface(typeface, Typeface.BOLD)
        }
        sizeHeader.addView(tvSizeLabel)
        sizeHeader.addView(tvSizeValue)
        container.addView(sizeHeader)

        val sizeSeek = SeekBar(this).apply {
            max = 90 // 60% .. 150%
            progress = 40 // 100%
            progressTintList = accentTint
            thumbTintList = accentTint
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    sizePercent = 60 + p
                    tvSizeValue.text = "$sizePercent%"
                }
                override fun onStartTrackingTouch(s: SeekBar?) = Unit
                override fun onStopTrackingTouch(s: SeekBar?) = Unit
            })
        }
        container.addView(sizeSeek)

        // Color Options (HorizontalScrollView so all choices fit cleanly on every screen)
        val tvColorLabel = TextView(this).apply {
            text = "Text Color"
            textSize = 13f
            setTextColor(textSecondary)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        container.addView(tvColorLabel)

        var customPickedColor = Color.parseColor("#1E90FF")
        val customSentinelTag = 1

        val colorScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        }
        val colorGroup = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
        }
        val colors = listOf(
            "Auto" to 0,
            "White" to Color.WHITE,
            "Black" to Color.BLACK,
            "Yellow" to Color.parseColor("#FFD600"),
            "Cyan" to Color.parseColor("#00E5FF"),
            "Custom" to customSentinelTag
        )
        lateinit var customRadio: RadioButton
        colors.forEachIndexed { idx, (label, colorVal) ->
            val rb = RadioButton(this).apply {
                text = label
                tag = colorVal
                id = View.generateViewId()
                textSize = 12.5f
                setTextColor(textPrimary)
                buttonTintList = accentTint
                setPadding(dp(2), 0, dp(10), 0)
                isChecked = idx == 0
            }
            if (colorVal == customSentinelTag) customRadio = rb
            colorGroup.addView(rb)
        }
        colorScroll.addView(colorGroup)
        container.addView(colorScroll)

        // Custom Color Swatch + Picker Button
        val customRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        val colorSwatch = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(10) }
        }
        fun refreshSwatch(c: Int) {
            colorSwatch.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(c)
                setStroke(dp(1), pillStroke)
            }
        }
        refreshSwatch(customPickedColor)

        val btnPickCustom = TextView(this).apply {
            text = "Pick Custom Color"
            textSize = 12.5f
            setTextColor(accentColor)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(14), dp(7), dp(14), dp(7))
            background = GradientDrawable().apply {
                cornerRadius = 18 * density
                setColor(pillFill)
                setStroke(dp(1), pillStroke)
            }
        }
        fun openCustomColorPicker() {
            ColorPickerDialogHelper.show(this, customPickedColor) { picked ->
                customPickedColor = picked
                refreshSwatch(picked)
                customRadio.isChecked = true
            }
        }
        btnPickCustom.setOnClickListener { openCustomColorPicker() }
        colorSwatch.setOnClickListener { openCustomColorPicker() }
        customRadio.setOnClickListener { openCustomColorPicker() }

        customRow.addView(colorSwatch)
        customRow.addView(btnPickCustom)
        container.addView(customRow)

        var boldTouched = false
        val boldCheck = CheckBox(this).apply {
            text = "Bold text"
            isChecked = false
            textSize = 13.5f
            setTextColor(textPrimary)
            buttonTintList = accentTint
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
            setOnCheckedChangeListener { _, _ -> boldTouched = true }
        }
        container.addView(boldCheck)

        AlertDialog.Builder(this)
            .setTitle("Edit Photo Text")
            .setView(scrollView)
            .setPositiveButton("Apply") { _, _ ->
                val newText = input.text.toString()
                val checkedId = colorGroup.checkedRadioButtonId
                val selectedBtn = colorGroup.findViewById<RadioButton>(checkedId)
                val tagVal = (selectedBtn?.tag as? Int) ?: 0
                val chosenColor = if (tagVal == customSentinelTag) customPickedColor else tagVal
                val sizeScale = (sizePercent / 100f).coerceIn(0.60f, 1.50f)
                replaceTextInPhoto(targetBox, newText, chosenColor, boldCheck.isChecked, boldTouched, sizeScale)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /**
     * Measures the actual ink bounding box (ink height & horizontal start) inside [box]
     * before erasing, ignoring empty box padding and accidental table border lines at edges.
     */
    private fun measureActualInkBounds(bmp: Bitmap, box: Rect, bgColor: Int): InkMetrics {
        val left = box.left.coerceIn(0, bmp.width - 1)
        val right = box.right.coerceIn(left + 1, bmp.width)
        val top = box.top.coerceIn(0, bmp.height - 1)
        val bottom = box.bottom.coerceIn(top + 1, bmp.height)
        val w = right - left
        val h = bottom - top
        if (w < 3 || h < 4) return InkMetrics(top, bottom - 1, left, right - 1, false)

        val bgR = Color.red(bgColor)
        val bgG = Color.green(bgColor)
        val bgB = Color.blue(bgColor)

        val stepX = (w / 100).coerceAtLeast(1)
        val topRowY = (top - 2).coerceAtLeast(0)
        val botRowY = (bottom + 1).coerceAtMost(bmp.height - 1)

        // First pass: find peak contrast inside the box for adaptive thresholding on phone photos
        var maxDiff = 0
        for (y in top until bottom) {
            var x = left
            while (x < right) {
                val px = bmp.getPixel(x, y)
                val d = kotlin.math.abs(Color.red(px) - bgR) +
                    kotlin.math.abs(Color.green(px) - bgG) +
                    kotlin.math.abs(Color.blue(px) - bgB)
                if (d > maxDiff) maxDiff = d
                x += stepX
            }
        }
        val thresh = (maxDiff * 0.34f).toInt().coerceIn(36, 95)

        val rowInk = IntArray(h)
        val rowSamples = IntArray(h)
        val rowMinX = IntArray(h) { right }
        val rowMaxX = IntArray(h) { left }

        for (y in top until bottom) {
            val wy = (y - top).toFloat() / h.toFloat().coerceAtLeast(1f)
            val ri = y - top
            var x = left
            while (x < right) {
                val pTop = bmp.getPixel(x, topRowY)
                val pBot = bmp.getPixel(x, botRowY)
                // Guard against dark table borders at top/bottom edge
                val dTop = kotlin.math.abs(Color.red(pTop) - bgR) + kotlin.math.abs(Color.green(pTop) - bgG) + kotlin.math.abs(Color.blue(pTop) - bgB)
                val dBot = kotlin.math.abs(Color.red(pBot) - bgR) + kotlin.math.abs(Color.green(pBot) - bgG) + kotlin.math.abs(Color.blue(pBot) - bgB)
                val refTop = if (dTop < 75) pTop else bgColor
                val refBot = if (dBot < 75) pBot else bgColor

                val locR = (Color.red(refTop) * (1f - wy) + Color.red(refBot) * wy).toInt()
                val locG = (Color.green(refTop) * (1f - wy) + Color.green(refBot) * wy).toInt()
                val locB = (Color.blue(refTop) * (1f - wy) + Color.blue(refBot) * wy).toInt()

                val px = bmp.getPixel(x, y)
                val diff = kotlin.math.abs(Color.red(px) - locR) +
                    kotlin.math.abs(Color.green(px) - locG) +
                    kotlin.math.abs(Color.blue(px) - locB)
                rowSamples[ri]++
                if (diff > thresh) {
                    rowInk[ri]++
                    if (x < rowMinX[ri]) rowMinX[ri] = x
                    if (x > rowMaxX[ri]) rowMaxX[ri] = x
                }
                x += stepX
            }
        }

        // Ignore solid horizontal table borders accidentally caught at top/bottom rows (>82% solid ink)
        for (ri in 0 until h) {
            if (rowSamples[ri] > 0 && rowInk[ri].toFloat() / rowSamples[ri].toFloat() > 0.82f) {
                rowInk[ri] = 0
            }
        }

        var peakIdx = -1
        var peakVal = 0
        for (ri in 0 until h) {
            if (rowInk[ri] > peakVal) {
                peakVal = rowInk[ri]
                peakIdx = ri
            }
        }
        if (peakIdx == -1 || peakVal < 2) {
            return InkMetrics(top, bottom - 1, left, right - 1, false)
        }

        val minRowInk = (peakVal * 0.10f).toInt().coerceAtLeast(1)
        var inkTopIdx = peakIdx
        var gap = 0
        for (ri in peakIdx - 1 downTo 0) {
            if (rowInk[ri] >= minRowInk) {
                inkTopIdx = ri
                gap = 0
            } else {
                gap++
                if (gap > 2) break
            }
        }

        var inkBotIdx = peakIdx
        gap = 0
        for (ri in peakIdx + 1 until h) {
            if (rowInk[ri] >= minRowInk) {
                inkBotIdx = ri
                gap = 0
            } else {
                gap++
                if (gap > 2) break
            }
        }

        var inkLeft = right
        var inkRight = left
        for (ri in inkTopIdx..inkBotIdx) {
            if (rowInk[ri] >= minRowInk) {
                if (rowMinX[ri] < inkLeft) inkLeft = rowMinX[ri]
                if (rowMaxX[ri] > inkRight) inkRight = rowMaxX[ri]
            }
        }
        if (inkLeft >= inkRight) {
            inkLeft = left
            inkRight = right - 1
        }

        val finalTop = top + inkTopIdx
        val finalBot = top + inkBotIdx
        return InkMetrics(finalTop, finalBot, inkLeft, inkRight, (finalBot - finalTop + 1) >= 4)
    }

    private fun replaceTextInPhoto(
        box: Rect,
        newText: String,
        chosenColor: Int,
        isBold: Boolean,
        boldExplicit: Boolean = false,
        sizeScale: Float = 1.0f
    ) {
        val src = currentBitmap ?: return
        lifecycleScope.launch {
            val updated = withContext(Dispatchers.Default) {
                val out = src.copy(Bitmap.Config.ARGB_8888, true)

                // Sample exact background, ink bounds & foreground ink color BEFORE erasing
                val (bgColor, _) = sampleBorderBackground(out, box)
                val ink = measureActualInkBounds(out, box, bgColor)
                val textColor = if (chosenColor != 0) chosenColor else sampleAccurateTextColor(out, box, bgColor)
                val useBold = if (boldExplicit) isBold else detectBoldness(out, box, bgColor)

                // 1. Table-safe gradient-preserving background reconstruction tightly around ink
                val erasePad = 2
                val eraseLeft = if (ink.valid) minOf(box.left, ink.left) - erasePad else box.left - erasePad
                val eraseTop = if (ink.valid) (ink.top - erasePad).coerceAtLeast(box.top - 1) else box.top - erasePad
                val eraseRight = if (ink.valid) maxOf(box.right, ink.right) + erasePad else box.right + erasePad
                val eraseBot = if (ink.valid) (ink.bottom + erasePad).coerceAtMost(box.bottom + 1) else box.bottom + erasePad

                val rx = eraseLeft.coerceAtLeast(2)
                val ry = eraseTop.coerceAtLeast(2)
                val rw = (eraseRight - rx).coerceAtMost(out.width - rx - 3)
                val rh = (eraseBot - ry).coerceAtMost(out.height - ry - 3)
                if (rw > 2 && rh > 2) {
                    reconstructGradientBackground(out, rx, ry, rw, rh, bgColor)
                }

                // 2. Render replacement text sized directly to measured ink height (Bangla & English)
                if (newText.isNotBlank()) {
                    val hasBangla = newText.any { it in '\u0980'..'\u09FF' }
                    val tf = try {
                        if (hasBangla) {
                            val assetFont = if (useBold) "fonts/HindSiliguri-Bold.ttf" else "fonts/HindSiliguri-Regular.ttf"
                            Typeface.createFromAsset(assets, assetFont)
                        } else {
                            Typeface.create(
                                Typeface.SANS_SERIF,
                                if (useBold) Typeface.BOLD else Typeface.NORMAL
                            )
                        }
                    } catch (_: Exception) {
                        Typeface.create(Typeface.SANS_SERIF, if (useBold) Typeface.BOLD else Typeface.NORMAL)
                    }

                    val canvas = Canvas(out)
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                        color = textColor
                        typeface = tf
                        textAlign = Paint.Align.LEFT
                    }

                    val targetInkH = if (ink.valid) {
                        (ink.bottom - ink.top + 1).toFloat()
                    } else {
                        (box.height() * 0.65f).coerceAtLeast(12f)
                    }

                    val probe = when {
                        hasBangla -> "আকি"
                        newText.none { it in 'a'..'z' } -> "H0"
                        newText.any { it in "gjpqy" } -> "Hg"
                        else -> "Hx"
                    }
                    val refSize = 100f
                    paint.textSize = refSize
                    val probeBounds = Rect()
                    paint.getTextBounds(probe, 0, probe.length, probeBounds)
                    val refInkH = probeBounds.height().toFloat().coerceAtLeast(1f)
                    val baseSize = (targetInkH * (refSize / refInkH))
                        .coerceIn(8f, box.height().toFloat().coerceAtLeast(14f) * 1.5f)
                    paint.textSize = (baseSize * sizeScale.coerceIn(0.60f, 1.50f)).coerceAtLeast(8f)

                    val startX = if (ink.valid) ink.left.toFloat() else box.left.toFloat()
                    val maxW = (out.width - startX - 12f).coerceAtLeast(box.width().toFloat())
                    val measuredW = paint.measureText(newText)
                    if (measuredW > maxW && measuredW > 0f) {
                        paint.textSize = (paint.textSize * (maxW / measuredW)).coerceAtLeast(8f)
                    }

                    val drawBounds = Rect()
                    paint.getTextBounds(newText, 0, newText.length, drawBounds)
                    val inkCenterY = if (ink.valid) (ink.top + ink.bottom) / 2f else box.exactCenterY()
                    val baselineY = inkCenterY - (drawBounds.top + drawBounds.bottom) / 2f
                    val drawX = startX - drawBounds.left.toFloat()
                    canvas.drawText(newText, drawX, baselineY, paint)
                }
                out
            }
            if (bitmapUndoStack.size >= 10) bitmapUndoStack.removeFirst()
            bitmapUndoStack.addLast(src)
            currentBitmap = updated
            binding.ivPhotoPreview.setImageBitmap(updated)
            scanTextInPhoto(updated)
            Toast.makeText(this@PhotoEditorActivity, "Text updated! Tap Save when done.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun sampleBorderBackground(bmp: Bitmap, box: Rect): Pair<Int, Boolean> {
        val samples = mutableListOf<Int>()
        val topY = (box.top - 4).coerceIn(0, bmp.height - 1)
        val botY = (box.bottom + 4).coerceIn(0, bmp.height - 1)
        val leftX = (box.left - 4).coerceIn(0, bmp.width - 1)
        val rightX = (box.right + 4).coerceIn(0, bmp.width - 1)

        val stepX = (box.width() / 8).coerceAtLeast(1)
        var x = box.left.coerceIn(0, bmp.width - 1)
        while (x <= box.right.coerceIn(0, bmp.width - 1)) {
            samples.add(bmp.getPixel(x, topY))
            samples.add(bmp.getPixel(x, botY))
            x += stepX
        }
        samples.add(bmp.getPixel(leftX, box.centerY().coerceIn(0, bmp.height - 1)))
        samples.add(bmp.getPixel(rightX, box.centerY().coerceIn(0, bmp.height - 1)))

        val rs = samples.map { Color.red(it) }.sorted()
        val gs = samples.map { Color.green(it) }.sorted()
        val bs = samples.map { Color.blue(it) }.sorted()
        val medR = rs[rs.size / 2]
        val medG = gs[gs.size / 2]
        val medB = bs[bs.size / 2]

        // Check if border is visually uniform (e.g., solid UI card/background)
        var maxSpread = 0
        for (px in samples) {
            val spread = kotlin.math.abs(Color.red(px) - medR) +
                kotlin.math.abs(Color.green(px) - medG) +
                kotlin.math.abs(Color.blue(px) - medB)
            if (spread > maxSpread) maxSpread = spread
        }
        return Color.rgb(medR, medG, medB) to (maxSpread < 55)
    }

    private fun sampleAccurateTextColor(bmp: Bitmap, box: Rect, bgColor: Int): Int {
        val bgR = Color.red(bgColor)
        val bgG = Color.green(bgColor)
        val bgB = Color.blue(bgColor)
        val candidates = mutableListOf<Pair<Int, Int>>()

        val stepX = (box.width() / 16).coerceAtLeast(1)
        val stepY = (box.height() / 10).coerceAtLeast(1)
        var y = box.top.coerceAtLeast(0)
        while (y < box.bottom.coerceAtMost(bmp.height)) {
            var x = box.left.coerceAtLeast(0)
            while (x < box.right.coerceAtMost(bmp.width)) {
                val px = bmp.getPixel(x, y)
                val diff = kotlin.math.abs(Color.red(px) - bgR) +
                    kotlin.math.abs(Color.green(px) - bgG) +
                    kotlin.math.abs(Color.blue(px) - bgB)
                if (diff > 60) {
                    candidates.add(diff to px)
                }
                x += stepX
            }
            y += stepY
        }
        if (candidates.isEmpty()) {
            val lum = 0.299 * bgR + 0.587 * bgG + 0.114 * bgB
            return if (lum > 128) Color.BLACK else Color.WHITE
        }
        // Take top 25% strongest-contrast ink pixels and compute median RGB for exact color match
        val topInk = candidates.sortedByDescending { it.first }.take((candidates.size / 4).coerceAtLeast(1))
        val r = topInk.map { Color.red(it.second) }.sorted()[topInk.size / 2]
        val g = topInk.map { Color.green(it.second) }.sorted()[topInk.size / 2]
        val b = topInk.map { Color.blue(it.second) }.sorted()[topInk.size / 2]
        return Color.rgb(r, g, b)
    }

    private fun detectBoldness(bmp: Bitmap, box: Rect, bgColor: Int): Boolean {
        val bgR = Color.red(bgColor)
        val bgG = Color.green(bgColor)
        val bgB = Color.blue(bgColor)
        var total = 0
        var ink = 0
        val stepX = (box.width() / 20).coerceAtLeast(1)
        val stepY = (box.height() / 10).coerceAtLeast(1)
        var y = box.top.coerceAtLeast(0)
        while (y < box.bottom.coerceAtMost(bmp.height)) {
            var x = box.left.coerceAtLeast(0)
            while (x < box.right.coerceAtMost(bmp.width)) {
                val px = bmp.getPixel(x, y)
                val diff = kotlin.math.abs(Color.red(px) - bgR) +
                    kotlin.math.abs(Color.green(px) - bgG) +
                    kotlin.math.abs(Color.blue(px) - bgB)
                total++
                if (diff > 85) ink++
                x += stepX
            }
            y += stepY
        }
        return total > 0 && (ink.toFloat() / total.toFloat()) > 0.28f
    }

    private fun loadPhoto(uri: Uri) {
        lifecycleScope.launch {
            val bmp = withContext(Dispatchers.IO) {
                try {
                    contentResolver.openInputStream(uri)?.use { stream ->
                        BitmapFactory.decodeStream(stream)?.copy(Bitmap.Config.ARGB_8888, true)
                    }
                } catch (_: Exception) {
                    null
                }
            }
            if (bmp == null) {
                Toast.makeText(this@PhotoEditorActivity, "Could not load photo", Toast.LENGTH_SHORT).show()
                finish()
                return@launch
            }
            currentBitmap = bmp
            binding.ivPhotoPreview.setImageBitmap(bmp)
            binding.photoOverlay.setVideoDimensions(bmp.width, bmp.height)
            binding.textOverlay.setImageSize(bmp.width, bmp.height)
            binding.tvPhotoMeta.text = "${bmp.width}×${bmp.height}"
            if (isEditTextMode) {
                scanTextInPhoto(bmp)
            } else if (specialPhotoTool == "COMPRESS") {
                updatePhotoCompressUi()
            }
        }
    }

    private fun applyPhotoEdit() {
        val src = currentBitmap ?: return
        val boxes = binding.photoOverlay.computePixelBoxes(src.width, src.height)
        if (boxes.isEmpty()) return

        lifecycleScope.launch {
            val updated = withContext(Dispatchers.Default) {
                when (currentMode) {
                    RemovalMode.CROP -> {
                        val b = boxes.first()
                        val w = b.w.coerceAtMost(src.width - b.x)
                        val h = b.h.coerceAtMost(src.height - b.y)
                        Bitmap.createBitmap(src, b.x, b.y, w, h).copy(Bitmap.Config.ARGB_8888, true)
                    }
                    RemovalMode.SMART_ERASE -> {
                        val out = src.copy(Bitmap.Config.ARGB_8888, true)
                        boxes.forEach { b -> delogoRegion(out, b.x, b.y, b.w, b.h) }
                        out
                    }
                    RemovalMode.BLUR -> {
                        val out = src.copy(Bitmap.Config.ARGB_8888, true)
                        boxes.forEach { b -> blurRegion(out, b.x, b.y, b.w, b.h, radius = 10) }
                        out
                    }
                }
            }
            if (bitmapUndoStack.size >= 10) bitmapUndoStack.removeFirst()
            bitmapUndoStack.addLast(src)
            currentBitmap = updated
            binding.ivPhotoPreview.setImageBitmap(updated)
            binding.photoOverlay.setVideoDimensions(updated.width, updated.height)
            binding.textOverlay.setImageSize(updated.width, updated.height)
            binding.tvPhotoMeta.text = "${updated.width}×${updated.height}"
            Toast.makeText(this@PhotoEditorActivity, "Applied! Tap Save to export.", Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Exact Coons-patch bilinear gradient reconstruction from the 4 clean border edges
     * (zero flat patch, zero blur). Reproduces both solid backgrounds and smooth gradients seamlessly.
     */
    private fun reconstructGradientBackground(
        bmp: Bitmap,
        x0: Int,
        y0: Int,
        w: Int,
        h: Int,
        fallbackBg: Int = 0
    ) {
        val bw = bmp.width
        val bh = bmp.height
        val xStart = x0.coerceAtLeast(2)
        val yStart = y0.coerceAtLeast(2)
        val xEnd = (x0 + w).coerceAtMost(bw - 3)
        val yEnd = (y0 + h).coerceAtMost(bh - 3)
        val rw = (xEnd - xStart).coerceAtLeast(1)
        val rh = (yEnd - yStart).coerceAtLeast(1)

        val pixels = IntArray(bw * bh)
        bmp.getPixels(pixels, 0, bw, 0, 0, bw, bh)

        val useFallback = fallbackBg != 0
        val fbR = Color.red(fallbackBg)
        val fbG = Color.green(fallbackBg)
        val fbB = Color.blue(fallbackBg)
        fun safeEdge(px: Int): Int {
            if (!useFallback) return px
            val d = kotlin.math.abs(Color.red(px) - fbR) +
                kotlin.math.abs(Color.green(px) - fbG) +
                kotlin.math.abs(Color.blue(px) - fbB)
            return if (d > 75) fallbackBg else px
        }

        val pTL = safeEdge(pixels[(yStart - 2) * bw + (xStart - 2)])
        val pTR = safeEdge(pixels[(yStart - 2) * bw + (xEnd + 2)])
        val pBL = safeEdge(pixels[(yEnd + 2) * bw + (xStart - 2)])
        val pBR = safeEdge(pixels[(yEnd + 2) * bw + (xEnd + 2)])

        for (y in yStart..yEnd) {
            val wy = (y - yStart).toFloat() / rh.toFloat()
            val pLeft = safeEdge(pixels[y * bw + (xStart - 2)])
            val pRight = safeEdge(pixels[y * bw + (xEnd + 2)])
            for (x in xStart..xEnd) {
                val wx = (x - xStart).toFloat() / rw.toFloat()
                val pTop = safeEdge(pixels[(yStart - 2) * bw + x])
                val pBot = safeEdge(pixels[(yEnd + 2) * bw + x])

                val rV = Color.red(pTop) * (1f - wy) + Color.red(pBot) * wy
                val gV = Color.green(pTop) * (1f - wy) + Color.green(pBot) * wy
                val bV = Color.blue(pTop) * (1f - wy) + Color.blue(pBot) * wy

                val rH = Color.red(pLeft) * (1f - wx) + Color.red(pRight) * wx
                val gH = Color.green(pLeft) * (1f - wx) + Color.green(pRight) * wx
                val bH = Color.blue(pLeft) * (1f - wx) + Color.blue(pRight) * wx

                val rC = (1f - wx) * (1f - wy) * Color.red(pTL) +
                    wx * (1f - wy) * Color.red(pTR) +
                    (1f - wx) * wy * Color.red(pBL) +
                    wx * wy * Color.red(pBR)
                val gC = (1f - wx) * (1f - wy) * Color.green(pTL) +
                    wx * (1f - wy) * Color.green(pTR) +
                    (1f - wx) * wy * Color.green(pBL) +
                    wx * wy * Color.green(pBR)
                val bC = (1f - wx) * (1f - wy) * Color.blue(pTL) +
                    wx * (1f - wy) * Color.blue(pTR) +
                    (1f - wx) * wy * Color.blue(pBL) +
                    wx * wy * Color.blue(pBR)

                val r = (rH + rV - rC).toInt().coerceIn(0, 255)
                val g = (gH + gV - gC).toInt().coerceIn(0, 255)
                val b = (bH + bV - bC).toInt().coerceIn(0, 255)
                pixels[y * bw + x] = Color.rgb(r, g, b)
            }
        }
        bmp.setPixels(pixels, 0, bw, 0, 0, bw, bh)
    }

    private fun delogoRegion(bmp: Bitmap, x0: Int, y0: Int, w: Int, h: Int) {
        val bw = bmp.width
        val bh = bmp.height
        val xEnd = (x0 + w).coerceAtMost(bw - 2)
        val yEnd = (y0 + h).coerceAtMost(bh - 2)
        val xStart = x0.coerceAtLeast(1)
        val yStart = y0.coerceAtLeast(1)
        val rw = (xEnd - xStart).coerceAtLeast(1)
        val rh = (yEnd - yStart).coerceAtLeast(1)

        val pixels = IntArray(bw * bh)
        bmp.getPixels(pixels, 0, bw, 0, 0, bw, bh)

        for (y in yStart..yEnd) {
            val wy = (y - yStart).toFloat() / rh.toFloat()
            for (x in xStart..xEnd) {
                val wx = (x - xStart).toFloat() / rw.toFloat()
                val pLeft = pixels[y * bw + (xStart - 1)]
                val pRight = pixels[y * bw + (xEnd + 1)]
                val pTop = pixels[(yStart - 1) * bw + x]
                val pBot = pixels[(yEnd + 1) * bw + x]

                val rH = Color.red(pLeft) * (1f - wx) + Color.red(pRight) * wx
                val gH = Color.green(pLeft) * (1f - wx) + Color.green(pRight) * wx
                val bH = Color.blue(pLeft) * (1f - wx) + Color.blue(pRight) * wx

                val rV = Color.red(pTop) * (1f - wy) + Color.red(pBot) * wy
                val gV = Color.green(pTop) * (1f - wy) + Color.green(pBot) * wy
                val bV = Color.blue(pTop) * (1f - wy) + Color.blue(pBot) * wy

                val distX = minOf(wx, 1f - wx) + 0.01f
                val distY = minOf(wy, 1f - wy) + 0.01f
                val weightH = distY / (distX + distY)
                val weightV = distX / (distX + distY)

                val r = (rH * weightH + rV * weightV).toInt().coerceIn(0, 255)
                val g = (gH * weightH + gV * weightV).toInt().coerceIn(0, 255)
                val b = (bH * weightH + bV * weightV).toInt().coerceIn(0, 255)
                pixels[y * bw + x] = Color.rgb(r, g, b)
            }
        }
        bmp.setPixels(pixels, 0, bw, 0, 0, bw, bh)
        blurRegion(bmp, xStart, yStart, rw, rh, radius = 3)
    }

    private fun blurRegion(bmp: Bitmap, x0: Int, y0: Int, w: Int, h: Int, radius: Int) {
        val bw = bmp.width
        val bh = bmp.height
        val xStart = x0.coerceAtLeast(0)
        val yStart = y0.coerceAtLeast(0)
        val xEnd = (x0 + w).coerceAtMost(bw - 1)
        val yEnd = (y0 + h).coerceAtMost(bh - 1)
        val rw = xEnd - xStart + 1
        val rh = yEnd - yStart + 1
        if (rw <= 1 || rh <= 1) return

        val src = IntArray(rw * rh)
        val tmp = IntArray(rw * rh)
        bmp.getPixels(src, 0, rw, xStart, yStart, rw, rh)

        for (y in 0 until rh) {
            for (x in 0 until rw) {
                var rSum = 0; var gSum = 0; var bSum = 0; var cnt = 0
                for (dx in -radius..radius) {
                    val nx = (x + dx).coerceIn(0, rw - 1)
                    val p = src[y * rw + nx]
                    rSum += Color.red(p); gSum += Color.green(p); bSum += Color.blue(p); cnt++
                }
                tmp[y * rw + x] = Color.rgb(rSum / cnt, gSum / cnt, bSum / cnt)
            }
        }
        for (y in 0 until rh) {
            for (x in 0 until rw) {
                var rSum = 0; var gSum = 0; var bSum = 0; var cnt = 0
                for (dy in -radius..radius) {
                    val ny = (y + dy).coerceIn(0, rh - 1)
                    val p = tmp[ny * rw + x]
                    rSum += Color.red(p); gSum += Color.green(p); bSum += Color.blue(p); cnt++
                }
                src[y * rw + x] = Color.rgb(rSum / cnt, gSum / cnt, bSum / cnt)
            }
        }
        bmp.setPixels(src, 0, rw, xStart, yStart, rw, rh)
    }

    override fun onDestroy() {
        super.onDestroy()
        textRecognizer.close()
    }
}

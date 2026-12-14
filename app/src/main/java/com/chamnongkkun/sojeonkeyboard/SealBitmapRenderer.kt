package com.chamnongkkun.sojeonkeyboard

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.graphics.Typeface
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 1순위: 앱 내장 유니코드 18.0 개원소전 벡터 글꼴(KaiyuanSmallSeal-Regular.ttf, SIL OFL 1.1) — 오프라인 즉시 초고화질!
 * 2순위: 說文解字 원본 소전 스프라이트(pNNN.png, 영구 디스크 캐시) — 유니코드 미매핑 희귀자 보완
 * 글자 수(1글자/2글자/3글자/4글자/긴 문장)에 따라 창 크기와 픽셀 해상도를 자동 최적화합니다.
 */
object SealBitmapRenderer {

    private const val SHUOWEN_BASE = "https://meditator-farm.github.io/sojeon/shuowen/"
    private const val SEAL_FONT_ASSET = "fonts/KaiyuanSmallSeal-Regular.ttf"

    private val spriteMemoryCache = object : LruCache<Int, Bitmap>(24) {}

    @Volatile
    private var sealTypeface: Typeface? = null
    @Volatile
    private var fontLoadAttempted: Boolean = false

    fun getSealTypeface(context: Context): Typeface? {
        if (!fontLoadAttempted) {
            synchronized(this) {
                if (!fontLoadAttempted) {
                    sealTypeface = try {
                        Typeface.createFromAsset(context.assets, SEAL_FONT_ASSET)
                    } catch (_: Exception) {
                        null
                    }
                    fontLoadAttempted = true
                }
            }
        }
        return sealTypeface
    }

    /**
     * 說文 스프라이트 1장(pNNN.png) 불러오기 (메모리 -> 내부 저장소 캐시 -> 네트워크 다운로드 후 영구 저장)
     */
    suspend fun loadShuowenSprite(context: Context, page: Int): Bitmap? {
        spriteMemoryCache.get(page)?.let { return it }

        return withContext(Dispatchers.IO) {
            val dir = File(context.filesDir, "shuowen")
            if (!dir.exists()) dir.mkdirs()
            val fileName = "p${page.toString().padStart(3, '0')}.png"
            val localFile = File(dir, fileName)

            if (localFile.exists() && localFile.length() > 100) {
                val decoded = BitmapFactory.decodeFile(localFile.absolutePath)
                if (decoded != null) {
                    spriteMemoryCache.put(page, decoded)
                    return@withContext decoded
                }
            }

            try {
                val url = URL("$SHUOWEN_BASE$fileName")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 6000
                    readTimeout = 8000
                    requestMethod = "GET"
                }
                if (conn.responseCode == 200) {
                    val bytes = conn.inputStream.use { it.readBytes() }
                    localFile.writeBytes(bytes)
                    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    if (decoded != null) {
                        spriteMemoryCache.put(page, decoded)
                        return@withContext decoded
                    }
                }
                conn.disconnect()
            } catch (_: Exception) {
                // 오프라인/오류 시 null 반환
            }
            null
        }
    }

    /**
     * 벡터 소전 글자 1개를 지정된 정사각 셀(x, y, cell) 정중앙에 선명하게 그립니다.
     */
    private fun drawVectorSealInCell(
        canvas: Canvas,
        sealChar: String,
        x: Int,
        y: Int,
        cell: Int,
        paint: Paint
    ): Boolean {
        if (!paint.hasGlyph(sealChar)) return false
        paint.textSize = cell * 0.86f
        val bounds = Rect()
        paint.getTextBounds(sealChar, 0, sealChar.length, bounds)
        if (bounds.width() <= 0 || bounds.height() <= 0) return false

        // 글자가 셀 안에 여백을 두고 딱 맞게 들어가도록 자동 비율 보정
        val maxDim = max(bounds.width(), bounds.height()).toFloat()
        val targetDim = cell * 0.88f
        if (maxDim > targetDim) {
            paint.textSize = paint.textSize * (targetDim / maxDim)
            paint.getTextBounds(sealChar, 0, sealChar.length, bounds)
        }

        val cx = x + cell / 2f
        val cy = y + cell / 2f
        canvas.drawText(
            sealChar,
            cx - bounds.exactCenterX(),
            cy - bounds.exactCenterY(),
            paint
        )
        return true
    }

    /**
     * 한 글자 소전체 비트맵 생성 (키보드 상단 미리보기 바용 — 벡터 글꼴 1순위라 오프라인 0ms 즉시 표시!)
     */
    suspend fun getSingleSealBitmap(
        context: Context,
        ch: String,
        inkColor: Int = Color.parseColor("#1C1917")
    ): Bitmap? {
        val info = SojeonDict.getCharInfo(ch) ?: return null

        // 1순위: 내장 유니코드 18.0 개원소전 벡터 글꼴 (오프라인 즉시, 최상 화질)
        val tf = getSealTypeface(context)
        val hex = info.sealHex
        if (tf != null && !hex.isNullOrEmpty()) {
            val cp = hex.toIntOrNull(16)
            if (cp != null) {
                val sealStr = String(Character.toChars(cp))
                val size = 144
                val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(out)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                    color = inkColor
                    typeface = tf
                    textAlign = Paint.Align.LEFT
                }
                if (drawVectorSealInCell(canvas, sealStr, 0, 0, size, paint)) {
                    return out
                }
                out.recycle()
            }
        }

        // 2순위: 說文 원본 스프라이트
        val page = info.swPage ?: return null
        val cell = info.swCell ?: return null
        val sprite = loadShuowenSprite(context, page) ?: return null

        val tile = sprite.width / 10
        if (tile <= 0) return null
        val col = cell % 10
        val row = cell / 10
        val sx = col * tile
        val sy = row * tile
        if (sx + tile > sprite.width || sy + tile > sprite.height) return null

        val out = Bitmap.createBitmap(tile, tile, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = PorterDuffColorFilter(inkColor, PorterDuff.Mode.SRC_IN)
        }
        canvas.drawBitmap(
            sprite,
            Rect(sx, sy, sx + tile, sy + tile),
            Rect(0, 0, tile, tile),
            paint
        )
        return out
    }

    /**
     * 작성한 문장(한글 + 한자)을 글자 수(1자/2자/3자/4자/긴 문장)에 딱 맞게 자동 크기 조절된
     * 초고화질 PNG 파일로 렌더링합니다.
     */
    suspend fun renderNoteToPngFile(
        context: Context,
        text: String,
        hanjiPaper: Boolean = true,
        sealRedInk: Boolean = false,
        showKaishuCaption: Boolean = false,
        asJpeg: Boolean = false
    ): File? {
        if (text.isBlank()) return null

        val sealTf = getSealTypeface(context)

        // 벡터 글꼴로 못 그리는 글자만 說文 스프라이트 추가 로드
        val allChars = SojeonDict.splitCodePoints(text)
        val neededPages = HashSet<Int>()
        for (ch in allChars) {
            val cp = ch.codePointAt(0)
            if (SojeonDict.isHanjaCodePoint(cp)) {
                val info = SojeonDict.getCharInfo(ch)
                if (info?.swPage != null && (sealTf == null || info.sealHex.isNullOrEmpty())) {
                    neededPages.add(info.swPage)
                }
            }
        }
        val spriteMap = HashMap<Int, Bitmap>()
        for (p in neededPages) {
            loadShuowenSprite(context, p)?.let { spriteMap[p] = it }
        }

        return withContext(Dispatchers.Default) {
            // 줄 단위 분리 (한 줄 최대 8자 자동 줄바꿈 — 모바일 카톡에서 글자가 작아지지 않게)
            val maxPerLine = 8
            val lines = ArrayList<List<String>>()
            for (rawLine in text.split("\n")) {
                val arr = SojeonDict.splitCodePoints(rawLine)
                if (arr.isEmpty()) {
                    lines.add(emptyList())
                } else {
                    var idx = 0
                    while (idx < arr.size) {
                        lines.add(arr.subList(idx, min(idx + maxPerLine, arr.size)))
                        idx += maxPerLine
                    }
                }
            }

            val maxCols = max(1, lines.maxOfOrNull { it.size } ?: 1)
            val lineCount = max(1, lines.size)

            // ★ 1글자 / 2글자 / 3글자 / 4글자 / 긴 문장별 초고화질 픽셀 & 여백 자동 최적화 ★
            val cell: Int
            val charGap: Int
            val padX: Int
            val padY: Int
            when {
                lineCount == 1 && maxCols == 1 -> {
                    cell = 440; charGap = 0; padX = 64; padY = 64
                }
                lineCount == 1 && maxCols == 2 -> {
                    cell = 400; charGap = 36; padX = 60; padY = 60
                }
                lineCount == 1 && maxCols == 3 -> {
                    cell = 360; charGap = 32; padX = 56; padY = 56
                }
                lineCount == 1 && maxCols == 4 -> {
                    cell = 340; charGap = 28; padX = 52; padY = 52
                }
                maxCols <= 6 -> {
                    cell = 280; charGap = 22; padX = 46; padY = 46
                }
                else -> {
                    cell = 240; charGap = 18; padX = 42; padY = 42
                }
            }

            val captionH = if (showKaishuCaption) (cell * 0.26f).roundToInt() else 0
            val lineGap = (cell * 0.24f).roundToInt()

            // 실제 글자 수에 맞춘 내용 폭·높이 계산
            val width = padX * 2 + maxCols * cell + max(0, maxCols - 1) * charGap
            val contentH = lineCount * (cell + captionH) + max(0, lineCount - 1) * lineGap
            val rawHeight = padY * 2 + contentH

            // ★ 카카오톡 대화창 미리보기 양옆 잘림 방지 ★
            // 카톡은 가로:세로 비율이 약 1.8:1을 넘으면 미리보기에서 양옆을 강제로 자름(예: 4글자가 2글자로 잘림).
            // 가로가 긴 경우(3글자·4글자 등) 세로 비율을 1.70:1 이내로 자동 맞춰 위아래 균형 여백을 주면
            // 대화창에서 클릭하지 않아도 1~4글자 전체가 한눈에 안 잘리고 또렷하게 보입니다!
            val minHeightForKakao = (width / 1.70f).roundToInt()
            val height = max(rawHeight, minHeightForKakao)
            val startY = (height - contentH) / 2

            val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)

            // 1) 배경 (한지 또는 순백)
            val bgColor = if (hanjiPaper) Color.parseColor("#FAF6EE") else Color.WHITE
            canvas.drawColor(bgColor)

            // 은은한 외곽선 (해상도에 맞춘 선 두께)
            val inset = max(14f, padX * 0.34f)
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = max(3f, cell * 0.012f)
                color = if (hanjiPaper) Color.parseColor("#3CB83A2D") else Color.parseColor("#181C1917")
            }
            canvas.drawRect(inset, inset, width - inset, height - inset, borderPaint)

            val inkColor = if (sealRedInk) Color.parseColor("#9C2F24") else Color.parseColor("#1C1917")

            val vectorSealPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                color = inkColor
                typeface = sealTf ?: Typeface.SERIF
                textAlign = Paint.Align.LEFT
            }
            val spritePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                colorFilter = PorterDuffColorFilter(inkColor, PorterDuff.Mode.SRC_IN)
            }
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                color = inkColor
                textSize = cell * 0.70f
                typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
            }
            val captionPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                color = Color.parseColor("#991C1917")
                textSize = cell * 0.21f
                typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
                textAlign = Paint.Align.CENTER
            }

            lines.forEachIndexed { li, line ->
                // 가운데 정렬(여러 줄일 때 마지막 줄도 보기 좋게 왼쪽 정렬 유지)
                line.forEachIndexed { ci, ch ->
                    if (ch == " ") return@forEachIndexed
                    val x = padX + ci * (cell + charGap)
                    val y = startY + li * (cell + captionH + lineGap)
                    val cp = ch.codePointAt(0)
                    val isHanja = SojeonDict.isHanjaCodePoint(cp)
                    val info = if (isHanja) SojeonDict.getCharInfo(ch) else null

                    var drewSeal = false

                    // 1순위: 벡터 유니코드 18.0 개원소전 글꼴 (깨짐 ZERO, 최대 선명도!)
                    if (sealTf != null && info?.sealHex != null) {
                        val sealCp = info.sealHex.toIntOrNull(16)
                        if (sealCp != null) {
                            val sealStr = String(Character.toChars(sealCp))
                            drewSeal = drawVectorSealInCell(canvas, sealStr, x, y, cell, vectorSealPaint)
                        }
                    }

                    // 2순위: 說文 원본 스프라이트
                    if (!drewSeal && info?.swPage != null && info.swCell != null) {
                        val sprite = spriteMap[info.swPage]
                        if (sprite != null && sprite.width >= 10) {
                            val tile = sprite.width / 10
                            val col = info.swCell % 10
                            val row = info.swCell / 10
                            val sx = col * tile
                            val sy = row * tile
                            if (sx + tile <= sprite.width && sy + tile <= sprite.height) {
                                canvas.drawBitmap(
                                    sprite,
                                    Rect(sx, sy, sx + tile, sy + tile),
                                    Rect(x, y, x + cell, y + cell),
                                    spritePaint
                                )
                                drewSeal = true
                            }
                        }
                    }

                    // 3순위: 한글·기호·소전 미지원 한자
                    if (!drewSeal) {
                        val fm = textPaint.fontMetrics
                        val cy = y + cell / 2f - (fm.ascent + fm.descent) / 2f
                        canvas.drawText(ch, x + cell / 2f, cy, textPaint)
                    }

                    // 병기 모드: 아래에 선명한 해서체 표시
                    if (showKaishuCaption && isHanja) {
                        val fm = captionPaint.fontMetrics
                        val cy = y + cell + captionH / 2f - (fm.ascent + fm.descent) / 2f
                        canvas.drawText(ch, x + cell / 2f, cy, captionPaint)
                    }
                }
            }

            val outDir = File(context.cacheDir, "shared_images")
            if (!outDir.exists()) outDir.mkdirs()
            outDir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(5)?.forEach { it.delete() }

            val ext = if (asJpeg) "jpg" else "png"
            val outFile = File(outDir, "sojeon_${System.currentTimeMillis()}.$ext")
            FileOutputStream(outFile).use { fos ->
                if (asJpeg) {
                    bmp.compress(Bitmap.CompressFormat.JPEG, 95, fos)
                } else {
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
                }
            }
            bmp.recycle()
            outFile
        }
    }
}

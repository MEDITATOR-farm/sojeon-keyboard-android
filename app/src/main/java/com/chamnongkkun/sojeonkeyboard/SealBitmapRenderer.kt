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
 * 說文解字 소전체 스프라이트(10x10 격자)를 영구 디스크 캐시 + 메모리 캐시로 관리하고,
 * 카카오톡 전송용 소전체 PNG 카드 이미지를 생성합니다.
 */
object SealBitmapRenderer {

    private const val SHUOWEN_BASE = "https://meditator-farm.github.io/sojeon/shuowen/"

    private val spriteMemoryCache = object : LruCache<Int, Bitmap>(24) {}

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
                // 오프라인이거나 일시 오류 시 null 반환 -> 해서체 안전 대체 표시
            }
            null
        }
    }

    /**
     * 한 글자 소전체 비트맵 잘라내기 (미리보기 바/메모장 표시용)
     */
    suspend fun getSingleSealBitmap(
        context: Context,
        ch: String,
        inkColor: Int = Color.parseColor("#1C1917")
    ): Bitmap? {
        val info = SojeonDict.getCharInfo(ch) ?: return null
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
     * 작성한 문장(한글 + 한자)을 카톡 전송에 딱 알맞은 크기의 소전체 PNG 파일로 렌더링합니다.
     */
    suspend fun renderNoteToPngFile(
        context: Context,
        text: String,
        hanjiPaper: Boolean = true,
        sealRedInk: Boolean = false,
        showKaishuCaption: Boolean = false
    ): File? {
        if (text.isBlank()) return null

        // 필요한 스프라이트 먼저 모두 로드
        val allChars = SojeonDict.splitCodePoints(text)
        val neededPages = HashSet<Int>()
        for (ch in allChars) {
            val cp = ch.codePointAt(0)
            if (SojeonDict.isHanjaCodePoint(cp)) {
                SojeonDict.getCharInfo(ch)?.swPage?.let { neededPages.add(it) }
            }
        }
        val spriteMap = HashMap<Int, Bitmap>()
        for (p in neededPages) {
            loadShuowenSprite(context, p)?.let { spriteMap[p] = it }
        }

        return withContext(Dispatchers.Default) {
            // 카톡 대화창에 딱 예쁘고 선명한 크기
            val cell = 64
            val captionH = if (showKaishuCaption) 22 else 0
            val charGap = 6
            val lineGap = 16
            val padX = 30
            val padY = 26
            val maxPerLine = 10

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

            val width = max(180, padX * 2 + maxCols * (cell + charGap) - charGap)
            val height = max(110, padY * 2 + lineCount * (cell + captionH + lineGap) - lineGap)

            val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)

            // 1) 배경 (한지 또는 깔끔한 백지)
            val bgColor = if (hanjiPaper) Color.parseColor("#FAF6EE") else Color.WHITE
            canvas.drawColor(bgColor)

            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2f
                color = if (hanjiPaper) Color.parseColor("#38B83A2D") else Color.parseColor("#1A1C1917")
            }
            canvas.drawRect(10f, 10f, width - 10f, height - 10f, borderPaint)

            val inkColor = if (sealRedInk) Color.parseColor("#9C2F24") else Color.parseColor("#1C1917")

            val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                colorFilter = PorterDuffColorFilter(inkColor, PorterDuff.Mode.SRC_IN)
            }
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = inkColor
                textSize = (cell * 0.68f)
                typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
            }
            val captionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#991C1917")
                textSize = 16f
                typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
                textAlign = Paint.Align.CENTER
            }

            lines.forEachIndexed { li, line ->
                line.forEachIndexed { ci, ch ->
                    if (ch == " ") return@forEachIndexed
                    val x = padX + ci * (cell + charGap)
                    val y = padY + li * (cell + captionH + lineGap)
                    val cp = ch.codePointAt(0)
                    val isHanja = SojeonDict.isHanjaCodePoint(cp)
                    val info = if (isHanja) SojeonDict.getCharInfo(ch) else null

                    var drewSeal = false
                    if (info?.swPage != null && info.swCell != null) {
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
                                    glyphPaint
                                )
                                drewSeal = true
                            }
                        }
                    }

                    if (!drewSeal) {
                        val fm = textPaint.fontMetrics
                        val cy = y + cell / 2f - (fm.ascent + fm.descent) / 2f
                        canvas.drawText(ch, x + cell / 2f, cy, textPaint)
                    }

                    if (showKaishuCaption && isHanja) {
                        val fm = captionPaint.fontMetrics
                        val cy = y + cell + captionH / 2f - (fm.ascent + fm.descent) / 2f
                        canvas.drawText(ch, x + cell / 2f, cy, captionPaint)
                    }
                }
            }

            // FileProvider 공유 폴더(cache/shared_images)에 PNG 저장
            val outDir = File(context.cacheDir, "shared_images")
            if (!outDir.exists()) outDir.mkdirs()
            // 이전 임시 파일 정리 (최근 5개만 유지)
            outDir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(5)?.forEach { it.delete() }

            val outFile = File(outDir, "sojeon_${System.currentTimeMillis()}.png")
            FileOutputStream(outFile).use { fos ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
            }
            bmp.recycle()
            outFile
        }
    }
}

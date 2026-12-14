package com.chamnongkkun.sojeonkeyboard

import android.content.ClipDescription
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 참농꾼 소전 한자 키보드 (안드로이드 두벌식 커스텀 IME)
 * - 💬 카톡이미지 모드: 키보드 상단 한지 미리보기 칸에서 소전 문장을 만든 뒤 commitContent로 카톡에 바로 전송
 * - 篆 소전글자 모드: 해서체 선택 시 유니코드 18.0 소전 문자(U+3D000~) 직접 입력
 * - 漢 해서 모드: 일반 해서체 한자 직접 입력
 */
class SojeonInputMethodService : InputMethodService() {

    enum class OutputMode { KAKAO_IMAGE, SEAL_UNICODE, KAISHU }
    enum class KeyLayer { KO, EN, SYM }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val automata = HangulAutomata()

    private var outputMode: OutputMode = OutputMode.KAKAO_IMAGE
    private var keyLayer: KeyLayer = KeyLayer.KO
    private var shifted: Boolean = false

    // 카톡이미지 모드 스타일 & 버퍼
    private var hanjiPaper: Boolean = true
    private var sealRedInk: Boolean = false
    private var showKaishuCaption: Boolean = false
    private val sealBuffer = StringBuilder()

    // UI 참조
    private lateinit var rootLayout: LinearLayout
    private lateinit var modeBar: LinearLayout
    private lateinit var unicodeHintBar: LinearLayout
    private lateinit var previewContainer: LinearLayout
    private lateinit var previewGlyphRow: LinearLayout
    private lateinit var previewScroll: HorizontalScrollView
    private lateinit var sendBtn: TextView
    private lateinit var candidateScroll: HorizontalScrollView
    private lateinit var candidateRow: LinearLayout
    private lateinit var keysContainer: LinearLayout

    // 모드 버튼 참조
    private val modeButtons = mutableMapOf<OutputMode, TextView>()
    private var stylePaperBtn: TextView? = null
    private var styleInkBtn: TextView? = null
    private var styleBothBtn: TextView? = null

    override fun onCreate() {
        super.onCreate()
        scope.launch(Dispatchers.IO) {
            SojeonDict.ensureLoaded(applicationContext)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    override fun onCreateInputView(): View {
        rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#EFECE6"))
            setPadding(dp(4), dp(4), dp(4), dp(8))
        }

        buildModeBar()
        buildUnicodeHintBar()
        buildSealPreviewBar()
        buildCandidateBar()

        keysContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        rootLayout.addView(keysContainer)

        rebuildKeyboardRows()
        refreshModeUI()
        refreshSealPreview()

        return rootLayout
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        automata.reset()
        hideCandidates()
        refreshModeUI()
        refreshSealPreview()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        commitComposingIfNeeded()
        hideCandidates()
    }

    // =========================================================================
    // 1. 상단 모드 전환 바 (💬 이미지 | 篆 소전 | 漢 해서 + 한지/먹/병기 — 360dp 화면에서도 안 잘림!)
    // =========================================================================
    private fun buildModeBar() {
        val modeScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        modeBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(2), dp(2), dp(4))
        }

        val modes = listOf(
            OutputMode.KAKAO_IMAGE to "💬 이미지",
            OutputMode.SEAL_UNICODE to "篆 소전",
            OutputMode.KAISHU to "漢 해서"
        )
        modeButtons.clear()
        for ((mode, label) in modes) {
            val btn = TextView(this).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                maxLines = 1
                setPadding(dp(7), dp(4), dp(7), dp(4))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(3) }
                setOnClickListener {
                    commitComposingIfNeeded()
                    hideCandidates()
                    outputMode = mode
                    refreshModeUI()
                    refreshSealPreview()
                }
            }
            modeButtons[mode] = btn
            modeBar.addView(btn)
        }

        // 오른쪽 빈 공간 채우기
        modeBar.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })

        // 카톡이미지 모드 전용 작은 스타일 버튼들
        stylePaperBtn = makeTinyToggle("한지") {
            hanjiPaper = !hanjiPaper
            stylePaperBtn?.text = if (hanjiPaper) "한지" else "백지"
            refreshSealPreview()
        }
        styleInkBtn = makeTinyToggle("먹색") {
            sealRedInk = !sealRedInk
            styleInkBtn?.text = if (sealRedInk) "인주" else "먹색"
            refreshSealPreview()
        }
        styleBothBtn = makeTinyToggle("병기") {
            showKaishuCaption = !showKaishuCaption
            refreshModeUI()
            refreshSealPreview()
        }

        modeBar.addView(stylePaperBtn)
        modeBar.addView(styleInkBtn)
        modeBar.addView(styleBothBtn)

        modeScroll.addView(modeBar)
        rootLayout.addView(modeScroll)
    }

    private fun makeTinyToggle(label: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#57534E"))
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(dp(6), dp(4), dp(6), dp(4))
            background = roundedDrawable(Color.WHITE, dp(9), Color.parseColor("#D6D3D1"))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(3) }
            setOnClickListener { onClick() }
        }
    }

    // =========================================================================
    // 1-2. 篆 소전 모드 안내 바 (카톡 등 소전 글꼴 없는 앱에서 □로 보일 때 바로 이미지 모드 전환)
    // =========================================================================
    private fun buildUnicodeHintBar() {
        unicodeHintBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(dp(8), dp(5), dp(6), dp(5))
            background = roundedDrawable(Color.parseColor("#FEF3C7"), dp(10), Color.parseColor("#F59E0B"))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(dp(2), 0, dp(2), dp(4))
            }
        }

        unicodeHintBar.addView(TextView(this).apply {
            text = "💡 폰트 없는 앱(카톡 등)은 □로 보입니다"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTextColor(Color.parseColor("#78350F"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })

        unicodeHintBar.addView(TextView(this).apply {
            text = "💬 이미지로 보내기"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#191919"))
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = roundedDrawable(Color.parseColor("#FEE500"), dp(10), Color.parseColor("#E5CE00"))
            setOnClickListener {
                commitComposingIfNeeded()
                hideCandidates()
                outputMode = OutputMode.KAKAO_IMAGE
                refreshModeUI()
                refreshSealPreview()
            }
        })

        rootLayout.addView(unicodeHintBar)
    }

    // =========================================================================
    // 2. 카톡이미지 모드 전용 미니 소전 미리보기 바 + 전송 버튼
    // =========================================================================
    private fun buildSealPreviewBar() {
        previewContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(6), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(dp(2), 0, dp(2), dp(4))
            }
        }

        previewScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f)
        }
        previewGlyphRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        previewScroll.addView(previewGlyphRow)
        previewContainer.addView(previewScroll)

        // 비우기 버튼
        val clearBtn = TextView(this).apply {
            text = "✕"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Color.parseColor("#78716C"))
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setOnClickListener {
                automata.reset()
                sealBuffer.setLength(0)
                hideCandidates()
                refreshSealPreview()
            }
        }
        previewContainer.addView(clearBtn)

        // 노란색 카톡 전송 버튼
        sendBtn = TextView(this).apply {
            text = "전송"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#191919"))
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = roundedDrawable(Color.parseColor("#FEE500"), dp(14), Color.parseColor("#E5CE00"))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(4) }
            setOnClickListener { sendSealImageToApp() }
        }
        previewContainer.addView(sendBtn)

        rootLayout.addView(previewContainer)
    }

    private fun refreshModeUI() {
        for ((mode, btn) in modeButtons) {
            val selected = mode == outputMode
            btn.setTextColor(if (selected) Color.WHITE else Color.parseColor("#44403C"))
            btn.background = roundedDrawable(
                if (selected) Color.parseColor("#B83A2D") else Color.WHITE,
                dp(12),
                if (selected) Color.parseColor("#B83A2D") else Color.parseColor("#D6D3D1")
            )
        }

        val isImg = outputMode == OutputMode.KAKAO_IMAGE
        val isOwnApp = currentInputEditorInfo?.packageName == packageName
        unicodeHintBar.visibility = if (outputMode == OutputMode.SEAL_UNICODE && !isOwnApp) View.VISIBLE else View.GONE
        previewContainer.visibility = if (isImg) View.VISIBLE else View.GONE
        stylePaperBtn?.visibility = if (isImg) View.VISIBLE else View.GONE
        styleInkBtn?.visibility = if (isImg) View.VISIBLE else View.GONE
        styleBothBtn?.visibility = if (isImg) View.VISIBLE else View.GONE

        styleBothBtn?.apply {
            setTextColor(if (showKaishuCaption) Color.WHITE else Color.parseColor("#57534E"))
            background = roundedDrawable(
                if (showKaishuCaption) Color.parseColor("#1C1917") else Color.WHITE,
                dp(10),
                Color.parseColor("#D6D3D1")
            )
        }
    }

    private fun refreshSealPreview() {
        if (outputMode != OutputMode.KAKAO_IMAGE) return

        val bg = if (hanjiPaper) Color.parseColor("#FAF6EE") else Color.WHITE
        val border = if (hanjiPaper) Color.parseColor("#44B83A2D") else Color.parseColor("#D6D3D1")
        previewContainer.background = roundedDrawable(bg, dp(12), border)

        val displayText = sealBuffer.toString() + automata.currentComposing()
        previewGlyphRow.removeAllViews()

        if (displayText.isEmpty()) {
            previewGlyphRow.addView(TextView(this).apply {
                text = "한글 입력 → 漢 한자 선택 → 소전체 전송"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(Color.parseColor("#A8A29E"))
                setPadding(dp(4), 0, dp(4), 0)
            })
            return
        }

        val inkColor = if (sealRedInk) Color.parseColor("#9C2F24") else Color.parseColor("#1C1917")
        val glyphPx = dp(34)

        for (ch in SojeonDict.splitCodePoints(displayText)) {
            if (ch == "\n") {
                previewGlyphRow.addView(TextView(this).apply {
                    text = "↵"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setTextColor(Color.parseColor("#B83A2D"))
                    setPadding(dp(3), 0, dp(3), 0)
                })
                continue
            }
            if (ch == " ") {
                previewGlyphRow.addView(View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(12), dp(12))
                })
                continue
            }

            val cp = ch.codePointAt(0)
            val isHanja = SojeonDict.isHanjaCodePoint(cp)
            val info = if (isHanja) SojeonDict.getCharInfo(ch) else null

            if (isHanja && info?.hasSeal == true) {
                val cellBox = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(dp(1), 0, dp(1), 0)
                }
                val iv = ImageView(this).apply {
                    layoutParams = LinearLayout.LayoutParams(glyphPx, glyphPx)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }
                cellBox.addView(iv)
                if (showKaishuCaption) {
                    cellBox.addView(TextView(this).apply {
                        text = ch
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
                        setTextColor(Color.parseColor("#78716C"))
                        gravity = Gravity.CENTER
                    })
                }
                previewGlyphRow.addView(cellBox)

                // 비동기 소전체 비트맵 표시 (캐시되면 0ms 즉시 표시)
                scope.launch {
                    val bmp = SealBitmapRenderer.getSingleSealBitmap(applicationContext, ch, inkColor)
                    if (bmp != null) {
                        iv.setImageBitmap(bmp)
                    } else {
                        cellBox.removeView(iv)
                        cellBox.addView(
                            TextView(this@SojeonInputMethodService).apply {
                                text = ch
                                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                                typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
                                setTextColor(inkColor)
                            },
                            0
                        )
                    }
                }
            } else {
                previewGlyphRow.addView(TextView(this).apply {
                    text = ch
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
                    typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
                    setTextColor(inkColor)
                    setPadding(dp(1), 0, dp(1), 0)
                })
            }
        }

        previewScroll.post {
            previewScroll.fullScroll(View.FOCUS_RIGHT)
        }
    }

    // =========================================================================
    // 3. 해서체 한자 후보 선택 줄 (「漢 한자」 키를 누르면 열림!)
    // =========================================================================
    private fun buildCandidateBar() {
        candidateScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
            background = roundedDrawable(Color.parseColor("#FAF6EE"), dp(10), Color.parseColor("#44B83A2D"))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(dp(2), 0, dp(2), dp(4))
            }
        }
        candidateRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }
        candidateScroll.addView(candidateRow)
        rootLayout.addView(candidateScroll)
    }

    private fun hideCandidates() {
        if (::candidateScroll.isInitialized) {
            candidateScroll.visibility = View.GONE
            candidateRow.removeAllViews()
        }
    }

    private fun showHanjaCandidates() {
        if (!SojeonDict.isLoaded()) {
            scope.launch {
                withContext(Dispatchers.IO) { SojeonDict.ensureLoaded(applicationContext) }
                showHanjaCandidates()
            }
            return
        }

        // 조합 중인 글자를 먼저 확정해서 완성된 한글 음절을 만듦
        commitComposingIfNeeded()

        val beforeText = if (outputMode == OutputMode.KAKAO_IMAGE) {
            sealBuffer.toString()
        } else {
            currentInputConnection?.getTextBeforeCursor(6, 0)?.toString() ?: ""
        }

        val onlySeal = outputMode != OutputMode.KAISHU
        val candidates = SojeonDict.lookupCandidates(beforeText, onlyWithSeal = onlySeal)
        if (candidates.isEmpty()) {
            Toast.makeText(this, "커서 앞 한글에 맞는 소전 한자가 없습니다", Toast.LENGTH_SHORT).show()
            hideCandidates()
            return
        }

        candidateRow.removeAllViews()

        // 닫기 버튼
        candidateRow.addView(TextView(this).apply {
            text = "✕"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Color.parseColor("#78716C"))
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setOnClickListener { hideCandidates() }
        })

        // 해서체 한자 + 소전체 미리보기 + 훈음 후보 카드 나열 (최대 40개)
        val sealTf = SealBitmapRenderer.getSealTypeface(applicationContext)
        for (item in candidates.take(40)) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(10), dp(5), dp(10), dp(5))
                background = roundedDrawable(
                    if (item.isWord) Color.parseColor("#FEF3C7") else Color.WHITE,
                    dp(10),
                    if (item.isWord) Color.parseColor("#F59E0B") else Color.parseColor("#D6D3D1")
                )
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(5) }
                setOnClickListener { applyHanjaCandidate(item) }
            }

            val sealHex = if (!item.isWord) SojeonDict.getCharInfo(item.hanja)?.sealHex else null
            val sealCp = sealHex?.toIntOrNull(16)
            if (!item.isWord && sealTf != null && sealCp != null) {
                val glyphRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                }
                glyphRow.addView(TextView(this).apply {
                    text = item.hanja
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                    typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
                    setTextColor(Color.parseColor("#1C1917"))
                    setPadding(0, 0, dp(4), 0)
                })
                glyphRow.addView(TextView(this).apply {
                    text = String(Character.toChars(sealCp))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                    typeface = sealTf
                    setTextColor(Color.parseColor("#9C2F24"))
                })
                card.addView(glyphRow)
            } else {
                card.addView(TextView(this).apply {
                    text = item.hanja
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, if (item.isWord) 17f else 22f)
                    typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
                    setTextColor(Color.parseColor("#1C1917"))
                    gravity = Gravity.CENTER
                })
            }

            card.addView(TextView(this).apply {
                text = item.hun.ifEmpty { item.reading }
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                setTextColor(Color.parseColor("#57534E"))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                maxWidth = dp(92)
                gravity = Gravity.CENTER
            })

            candidateRow.addView(card)
        }

        candidateScroll.visibility = View.VISIBLE
        candidateScroll.scrollTo(0, 0)
    }

    private fun applyHanjaCandidate(item: HanjaCandidate) {
        when (outputMode) {
            OutputMode.KAKAO_IMAGE -> {
                val start = (sealBuffer.length - item.replaceLen).coerceAtLeast(0)
                sealBuffer.delete(start, sealBuffer.length)
                sealBuffer.append(item.hanja)
                refreshSealPreview()
            }
            OutputMode.SEAL_UNICODE -> {
                val ic = currentInputConnection ?: return
                ic.deleteSurroundingText(item.replaceLen, 0)
                val sealUnicode = SojeonDict.toSealUnicode(item.hanja)
                ic.commitText(sealUnicode, 1)
            }
            OutputMode.KAISHU -> {
                val ic = currentInputConnection ?: return
                ic.deleteSurroundingText(item.replaceLen, 0)
                ic.commitText(item.hanja, 1)
            }
        }
        hideCandidates()
    }

    // =========================================================================
    // 4. 카카오톡/앱으로 소전체 PNG 이미지 바로 전송 (commitContent + 안전 공유)
    // =========================================================================
    private fun sendSealImageToApp() {
        commitComposingIfNeeded()
        val textToSend = sealBuffer.toString().trim()
        if (textToSend.isEmpty()) {
            Toast.makeText(this, "먼저 소전 한자를 입력해 주세요", Toast.LENGTH_SHORT).show()
            return
        }

        sendBtn.isEnabled = false
        sendBtn.text = "…"

        scope.launch {
            try {
                val ic = currentInputConnection
                val editorInfo = currentInputEditorInfo
                val mimeTypes = if (editorInfo != null) {
                    EditorInfoCompat.getContentMimeTypes(editorInfo)
                } else {
                    emptyArray()
                }
                val supportsPng = mimeTypes.any { mime ->
                    ClipDescription.compareMimeTypes(mime, "image/png") ||
                        ClipDescription.compareMimeTypes(mime, "image/*")
                }
                val supportsJpeg = mimeTypes.any { mime ->
                    ClipDescription.compareMimeTypes(mime, "image/jpeg")
                }
                val useJpeg = !supportsPng && supportsJpeg
                val targetMime = if (useJpeg) "image/jpeg" else "image/png"

                val imgFile = SealBitmapRenderer.renderNoteToPngFile(
                    context = applicationContext,
                    text = textToSend,
                    hanjiPaper = hanjiPaper,
                    sealRedInk = sealRedInk,
                    showKaishuCaption = showKaishuCaption,
                    asJpeg = useJpeg
                )
                if (imgFile == null) {
                    Toast.makeText(this@SojeonInputMethodService, "이미지를 만들지 못했습니다", Toast.LENGTH_SHORT).show()
                    return@launch
                }

                val authority = "${packageName}.fileprovider"
                val contentUri = FileProvider.getUriForFile(applicationContext, authority, imgFile)

                var committed = false
                if (ic != null && editorInfo != null && (supportsPng || supportsJpeg)) {
                    try {
                        val contentInfo = InputContentInfoCompat(
                            contentUri,
                            ClipDescription("소전체 글씨", arrayOf(targetMime)),
                            null
                        )
                        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
                            InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION
                        } else {
                            0
                        }
                        committed = InputConnectionCompat.commitContent(ic, editorInfo, contentInfo, flags, null)
                    } catch (_: Exception) {
                        committed = false
                    }
                }

                if (committed) {
                    sealBuffer.setLength(0)
                    refreshSealPreview()
                } else {
                    // 이미지 직접 삽입을 지원하지 않는 앱(예: 일반 메모장)에서는 안드로이드 공유 창으로 연결
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = targetMime
                        putExtra(Intent.EXTRA_STREAM, contentUri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    val chooser = Intent.createChooser(shareIntent, "소전체 이미지 보내기").apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(chooser)
                    sealBuffer.setLength(0)
                    refreshSealPreview()
                }
            } finally {
                sendBtn.isEnabled = true
                sendBtn.text = "전송"
            }
        }
    }

    // =========================================================================
    // 5. 두벌식 한글 · 영문 · 숫자/기호 자판 렌더링
    // =========================================================================
    private fun rebuildKeyboardRows() {
        keysContainer.removeAllViews()
        when (keyLayer) {
            KeyLayer.KO -> buildKoreanRows()
            KeyLayer.EN -> buildEnglishRows()
            KeyLayer.SYM -> buildSymbolRows()
        }
    }

    private fun buildKoreanRows() {
        val r1 = if (shifted) {
            listOf("ㅃ", "ㅉ", "ㄸ", "ㄲ", "ㅆ", "ㅛ", "ㅕ", "ㅑ", "ㅒ", "ㅖ")
        } else {
            listOf("ㅂ", "ㅈ", "ㄷ", "ㄱ", "ㅅ", "ㅛ", "ㅕ", "ㅑ", "ㅐ", "ㅔ")
        }
        val r2 = listOf("ㅁ", "ㄴ", "ㅇ", "ㄹ", "ㅎ", "ㅗ", "ㅓ", "ㅏ", "ㅣ")
        val r3 = listOf("ㅋ", "ㅌ", "ㅊ", "ㅍ", "ㅠ", "ㅜ", "ㅡ")

        addCharRow(r1)
        addCharRow(r2, horizontalMarginDp = 14)

        val row3 = makeRowLayout()
        row3.addView(makeKeyButton(if (shifted) "⬆" else "⇧", weight = 1.4f, bgColor = if (shifted) "#B83A2D" else "#DDD8CE", textColor = if (shifted) "#FFFFFF" else "#1C1917") {
            shifted = !shifted
            rebuildKeyboardRows()
        })
        for (ch in r3) {
            row3.addView(makeKeyButton(ch, weight = 1f) { handleKoreanJamo(ch[0]) })
        }
        row3.addView(makeKeyButton("⌫", weight = 1.4f, bgColor = "#DDD8CE") { handleBackspace() })
        keysContainer.addView(row3)

        addBottomControlRow()
    }

    private fun buildEnglishRows() {
        val r1 = listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p").map { if (shifted) it.uppercase() else it }
        val r2 = listOf("a", "s", "d", "f", "g", "h", "j", "k", "l").map { if (shifted) it.uppercase() else it }
        val r3 = listOf("z", "x", "c", "v", "b", "n", "m").map { if (shifted) it.uppercase() else it }

        addCharRow(r1)
        addCharRow(r2, horizontalMarginDp = 14)

        val row3 = makeRowLayout()
        row3.addView(makeKeyButton(if (shifted) "⬆" else "⇧", weight = 1.4f, bgColor = if (shifted) "#B83A2D" else "#DDD8CE", textColor = if (shifted) "#FFFFFF" else "#1C1917") {
            shifted = !shifted
            rebuildKeyboardRows()
        })
        for (ch in r3) {
            row3.addView(makeKeyButton(ch, weight = 1f) { handleDirectChar(ch) })
        }
        row3.addView(makeKeyButton("⌫", weight = 1.4f, bgColor = "#DDD8CE") { handleBackspace() })
        keysContainer.addView(row3)

        addBottomControlRow()
    }

    private fun buildSymbolRows() {
        val r1 = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")
        val r2 = listOf("-", "/", ":", ";", "(", ")", "「", "」", "·", "~")
        val r3 = listOf("『", "』", ",", ".", "?", "!", "'", "\"")

        addCharRow(r1)
        addCharRow(r2)

        val row3 = makeRowLayout()
        for (ch in r3) {
            row3.addView(makeKeyButton(ch, weight = 1f) { handleDirectChar(ch) })
        }
        row3.addView(makeKeyButton("⌫", weight = 1.6f, bgColor = "#DDD8CE") { handleBackspace() })
        keysContainer.addView(row3)

        addBottomControlRow()
    }

    private fun addCharRow(chars: List<String>, horizontalMarginDp: Int = 0) {
        val row = makeRowLayout()
        if (horizontalMarginDp > 0) {
            row.setPadding(dp(horizontalMarginDp), 0, dp(horizontalMarginDp), 0)
        }
        for (ch in chars) {
            row.addView(makeKeyButton(ch, weight = 1f) {
                if (keyLayer == KeyLayer.KO) {
                    handleKoreanJamo(ch[0])
                } else {
                    handleDirectChar(ch)
                }
            })
        }
        keysContainer.addView(row)
    }

    private fun addBottomControlRow() {
        val row = makeRowLayout()

        // 123 <-> 한글 전환
        val symLabel = if (keyLayer == KeyLayer.SYM) "한글" else "123"
        row.addView(makeKeyButton(symLabel, weight = 1.3f, bgColor = "#DDD8CE", textSp = 13f) {
            commitComposingIfNeeded()
            keyLayer = if (keyLayer == KeyLayer.SYM) KeyLayer.KO else KeyLayer.SYM
            shifted = false
            rebuildKeyboardRows()
        })

        // 한/영 전환
        val langLabel = if (keyLayer == KeyLayer.EN) "한글" else "ENG"
        row.addView(makeKeyButton(langLabel, weight = 1.3f, bgColor = "#DDD8CE", textSp = 13f) {
            commitComposingIfNeeded()
            keyLayer = if (keyLayer == KeyLayer.EN) KeyLayer.KO else KeyLayer.EN
            shifted = false
            rebuildKeyboardRows()
        })

        // 핵심 시그니처 키: 「漢 한자」 변환 키 (Sino Korean Keyboard 방식!)
        row.addView(makeKeyButton("漢 한자", weight = 1.9f, bgColor = "#B83A2D", textColor = "#FFFFFF", textSp = 14f) {
            showHanjaCandidates()
        })

        // 스페이스바
        row.addView(makeKeyButton("스페이스", weight = 2.8f, textSp = 13f) {
            handleDirectChar(" ")
        })

        // 줄바꿈 / 엔터
        row.addView(makeKeyButton("↵", weight = 1.4f, bgColor = "#DDD8CE", textSp = 17f) {
            handleEnter()
        })

        keysContainer.addView(row)
    }

    // =========================================================================
    // 6. 입력 처리 로직 (두벌식 조합 · 백스페이스 · 엔터)
    // =========================================================================
    private fun handleKoreanJamo(jamo: Char) {
        hideCandidates()
        val res = automata.inputJamo(jamo)
        if (shifted) {
            shifted = false
            rebuildKeyboardRows()
        }

        if (outputMode == OutputMode.KAKAO_IMAGE) {
            if (res.committed.isNotEmpty()) sealBuffer.append(res.committed)
            refreshSealPreview()
        } else {
            val ic = currentInputConnection ?: return
            if (res.committed.isNotEmpty()) ic.commitText(res.committed, 1)
            if (res.composing.isNotEmpty()) {
                ic.setComposingText(res.composing, 1)
            } else {
                ic.finishComposingText()
            }
        }
    }

    private fun handleDirectChar(ch: String) {
        hideCandidates()
        commitComposingIfNeeded()
        if (shifted && keyLayer == KeyLayer.EN) {
            shifted = false
            rebuildKeyboardRows()
        }
        if (outputMode == OutputMode.KAKAO_IMAGE) {
            sealBuffer.append(ch)
            refreshSealPreview()
        } else {
            currentInputConnection?.commitText(ch, 1)
        }
    }

    private fun handleBackspace() {
        hideCandidates()
        if (automata.backspace()) {
            val comp = automata.currentComposing()
            if (outputMode == OutputMode.KAKAO_IMAGE) {
                refreshSealPreview()
            } else {
                val ic = currentInputConnection ?: return
                if (comp.isNotEmpty()) ic.setComposingText(comp, 1) else ic.commitText("", 1)
            }
            return
        }

        if (outputMode == OutputMode.KAKAO_IMAGE) {
            if (sealBuffer.isNotEmpty()) {
                val lastCp = sealBuffer.codePointBefore(sealBuffer.length)
                val count = Character.charCount(lastCp)
                sealBuffer.delete(sealBuffer.length - count, sealBuffer.length)
                refreshSealPreview()
            }
        } else {
            val ic = currentInputConnection ?: return
            val before = ic.getTextBeforeCursor(2, 0)?.toString() ?: ""
            if (before.isNotEmpty()) {
                val lastCp = before.codePointBefore(before.length)
                ic.deleteSurroundingText(Character.charCount(lastCp), 0)
            } else {
                sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
            }
        }
    }

    private fun handleEnter() {
        hideCandidates()
        commitComposingIfNeeded()
        if (outputMode == OutputMode.KAKAO_IMAGE) {
            sealBuffer.append("\n")
            refreshSealPreview()
        } else {
            val ic = currentInputConnection ?: return
            val editorInfo = currentInputEditorInfo
            val action = editorInfo?.imeOptions?.and(EditorInfo.IME_MASK_ACTION) ?: EditorInfo.IME_ACTION_NONE
            val isMultiLine = (editorInfo?.inputType?.and(android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE) ?: 0) != 0
            if (!isMultiLine && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
                ic.performEditorAction(action)
            } else {
                ic.commitText("\n", 1)
            }
        }
    }

    private fun commitComposingIfNeeded() {
        if (!automata.isComposing()) return
        val flushed = automata.flush()
        if (outputMode == OutputMode.KAKAO_IMAGE) {
            sealBuffer.append(flushed)
            refreshSealPreview()
        } else {
            currentInputConnection?.commitText(flushed, 1)
        }
    }

    // =========================================================================
    // 7. 뷰 헬퍼
    // =========================================================================
    private fun makeRowLayout(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4)
            }
        }
    }

    private fun makeKeyButton(
        label: String,
        weight: Float,
        bgColor: String = "#FFFFFF",
        textColor: String = "#1C1917",
        textSp: Float = 17f,
        onClick: () -> Unit
    ): TextView {
        return TextView(this).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(textColor))
            gravity = Gravity.CENTER
            background = roundedDrawable(Color.parseColor(bgColor), dp(8), Color.parseColor("#D6D3D1"))
            layoutParams = LinearLayout.LayoutParams(0, dp(45), weight).apply {
                setMargins(dp(2), 0, dp(2), 0)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun roundedDrawable(fillColor: Int, radiusPx: Int, strokeColor: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(fillColor)
            cornerRadius = radiusPx.toFloat()
            setStroke(1, strokeColor)
        }
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }
}

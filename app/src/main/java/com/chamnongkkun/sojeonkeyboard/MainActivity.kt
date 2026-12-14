package com.chamnongkkun.sojeonkeyboard

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 참농꾼 소전 한자 키보드 설정 안내 및 테스트 화면
 */
class MainActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var statusBadge: TextView
    private lateinit var dictInfoText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#FAF6EE"))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(40))
        }

        // 헤더
        root.addView(TextView(this).apply {
            text = "篆 참농꾼 소전 한자 키보드"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            setTextColor(Color.parseColor("#1C1917"))
        })

        root.addView(TextView(this).apply {
            text = "두벌식 한글 입력 → 漢 한자 키로 해서체 선택 → 소전체 전송"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(Color.parseColor("#57534E"))
            setPadding(0, dp(6), 0, dp(16))
        })

        // 현재 키보드 활성화 상태 배지
        statusBadge = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(16) }
        }
        root.addView(statusBadge)

        // 1단계 버튼: 안드로이드 설정에서 키보드 켜기
        root.addView(makeActionButton(
            title = "1단계 · 키보드 켜기 (설정 열기)",
            subtitle = "목록에서 「참농꾼 소전 한자 키보드」 스위치를 켜 주세요",
            bgColor = "#B83A2D",
            titleColor = "#FFFFFF",
            subColor = "#FDE8E6"
        ) {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        })

        // 2단계 버튼: 기본 키보드로 선택하기
        root.addView(makeActionButton(
            title = "2단계 · 기본 키보드로 선택하기",
            subtitle = "키보드 선택 창에서 「참농꾼 소전 한자 키보드」를 고르세요",
            bgColor = "#FEE500",
            titleColor = "#191919",
            subColor = "#57534E"
        ) {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showInputMethodPicker()
        })

        // 3단계: 테스트 입력창
        val testCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = roundedDrawable(Color.WHITE, dp(18), Color.parseColor("#E7E5E4"))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8); bottomMargin = dp(16) }
        }

        testCard.addView(TextView(this).apply {
            text = "3단계 · 바로 테스트해 보기"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#1C1917"))
        })

        testCard.addView(TextView(this).apply {
            text = "아래 칸을 눌러 키보드를 띄운 뒤, 한글(예: 천, 일, 온고지신)을 적고 빨간 「漢 한자」 키를 눌러 보세요!"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(Color.parseColor("#78716C"))
            setPadding(0, dp(4), 0, dp(10))
        })

        testCard.addView(EditText(this).apply {
            hint = "여기를 눌러 소전 한자 키보드를 테스트하세요… (篆 소전 모드에서도 바로 소전체로 보입니다!)"
            minLines = 3
            gravity = Gravity.TOP or Gravity.START
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = roundedDrawable(Color.parseColor("#FAF6EE"), dp(12), Color.parseColor("#D6D3D1"))
            // 앱 내장 유니코드 18.0 소전 글꼴 적용 -> '篆 소전' 모드로 입력한 진짜 유니코드 소전체가 바로 보임!
            SealBitmapRenderer.getSealTypeface(this@MainActivity)?.let { typeface = it }
        })
        root.addView(testCard)

        // 유니코드 18.0 소전 글꼴 다운로드 버튼 (갤럭시/PC 설치용 합본 글꼴 포함)
        root.addView(makeActionButton(
            title = "⬇️ 소전 글꼴(.ttf) 받기 (모바일·PC 겸용)",
            subtitle = "한글+소전 합본(ChamnongkkunSojeon-Batang3.ttf) 및 개원소전 원본 다운로드",
            bgColor = "#FFFFFF",
            titleColor = "#9C2F24",
            subColor = "#78716C"
        ) {
            val url = "https://github.com/MEDITATOR-farm/sojeon-keyboard-android/releases/tag/unicode18-seal-font"
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        })

        // 사용법 안내 카드
        val guideCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = roundedDrawable(Color.parseColor("#F5EFE4"), dp(16), Color.parseColor("#E5DAC8"))
        }

        guideCard.addView(TextView(this).apply {
            text = "💡 3가지 입력 모드 & 카톡 □ 깨짐 해결 안내"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#9C2F24"))
            setPadding(0, 0, 0, dp(6))
        })

        guideCard.addView(TextView(this).apply {
            text = """
                • 💬 이미지 (카카오톡 추천): 키보드 위 한지 칸에서 소전 문장을 만든 뒤 노란 [전송]을 누르면 상대방 폰에 글꼴이 없어도 100% 선명한 소전체로 전송됩니다.
                • 篆 소전 (유니코드 문자): 진짜 소전체 문자(U+3D000~)를 입력합니다. 위 3단계 테스트창에서는 바로 보이지만, 카카오톡 등 다른 앱은 폰트가 없어 □□□□로 보일 수 있습니다.
                • 漢 해서: 일반 해서체 한자를 입력합니다.

                📱 갤럭시 시스템 글꼴 안내:
                • 한글+소전 합본(ChamnongkkunSojeon-Batang3.ttf)을 적용하면 내 폰에서 □ 없이 보입니다(One UI 6 이하: zFont 3 / One UI 7 이상은 삼성 보안 정책으로 비공식 시스템 글꼴 교체가 제한됩니다).
                • 내 폰에 글꼴을 깔아도 상대방 폰에 없으면 상대방 카톡에는 □로 보이므로, 카톡 전송은 「💬 이미지」 모드를 권장합니다.
            """.trimIndent()
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
            setLineSpacing(dp(3).toFloat(), 1f)
            setTextColor(Color.parseColor("#44403C"))
        })

        val fontOk = SealBitmapRenderer.getSealTypeface(this) != null
        dictInfoText = TextView(this).apply {
            text = "사전 불러오는 중…"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(Color.parseColor("#78716C"))
            setPadding(0, dp(10), 0, 0)
        }
        guideCard.addView(dictInfoText)
        root.addView(guideCard)

        scroll.addView(root)
        setContentView(scroll)

        scope.launch {
            withContext(Dispatchers.IO) { SojeonDict.ensureLoaded(applicationContext) }
            val fontStatus = if (fontOk) "내장 소전 글꼴 정상(v1.3.0)" else "내장 글꼴 미탐지(스프라이트 대체)"
            dictInfoText.text =
                "$fontStatus · 한자 ${SojeonDict.totalChars}자 (소전 ${SojeonDict.withSealCount}자) · 낱말 ${SojeonDict.totalWords}개"
        }
    }

    override fun onResume() {
        super.onResume()
        refreshKeyboardStatus()
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    private fun refreshKeyboardStatus() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        val enabled = imm.enabledInputMethodList.any { it.packageName == packageName }
        val defaultIme = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD) ?: ""
        val selected = defaultIme.startsWith(packageName)

        when {
            enabled && selected -> {
                statusBadge.text = "✅ 준비 완료! 지금 바로 카카오톡 등에서 쓰실 수 있습니다."
                statusBadge.setTextColor(Color.parseColor("#166534"))
                statusBadge.background = roundedDrawable(Color.parseColor("#DCFCE7"), dp(12), Color.parseColor("#86EFAC"))
            }
            enabled -> {
                statusBadge.text = "🟡 1단계 완료! 이제 아래 [2단계]에서 기본 키보드로 선택해 주세요."
                statusBadge.setTextColor(Color.parseColor("#854D0E"))
                statusBadge.background = roundedDrawable(Color.parseColor("#FEF9C3"), dp(12), Color.parseColor("#FDE047"))
            }
            else -> {
                statusBadge.text = "⚪ 아직 키보드가 꺼져 있습니다. 아래 [1단계]부터 눌러 주세요."
                statusBadge.setTextColor(Color.parseColor("#57534E"))
                statusBadge.background = roundedDrawable(Color.WHITE, dp(12), Color.parseColor("#D6D3D1"))
            }
        }
    }

    private fun makeActionButton(
        title: String,
        subtitle: String,
        bgColor: String,
        titleColor: String,
        subColor: String,
        onClick: () -> Unit
    ): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = roundedDrawable(Color.parseColor(bgColor), dp(16), Color.parseColor("#22000000"))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }

            addView(TextView(context).apply {
                text = title
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor(titleColor))
            })
            addView(TextView(context).apply {
                text = subtitle
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(Color.parseColor(subColor))
                setPadding(0, dp(3), 0, 0)
            })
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

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}

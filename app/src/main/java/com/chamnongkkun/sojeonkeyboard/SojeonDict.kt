package com.chamnongkkun.sojeonkeyboard

import android.content.Context
import org.json.JSONObject

data class SealCharInfo(
    val hanja: String,
    val hun: String,
    val swPage: Int?,
    val swCell: Int?,
    val sealHex: String?,
    val isEdu: Boolean
) {
    val hasSeal: Boolean get() = swPage != null || !sealHex.isNullOrEmpty()
}

data class HanjaCandidate(
    val isWord: Boolean,
    val hanja: String,
    val reading: String,
    val hun: String,
    val replaceLen: Int,
    val hasSeal: Boolean,
    val isEdu: Boolean
)

/**
 * assets/sojeon-keyboard-dict.json 을 메모리로 불러와
 * 한글 음/단어 -> 해서체 후보 조회 및 소전체 매핑을 담당합니다.
 */
object SojeonDict {

    @Volatile
    private var loaded = false
    private val lock = Any()

    var totalChars: Int = 0
        private set
    var withSealCount: Int = 0
        private set
    var totalWords: Int = 0
        private set

    private val charMap = HashMap<String, SealCharInfo>(8500)
    private val yinMap = HashMap<String, String>(520)
    private val wordMap = HashMap<String, List<Pair<String, String>>>(700)

    fun isLoaded(): Boolean = loaded

    fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(lock) {
            if (loaded) return
            val jsonStr = context.assets.open("sojeon-keyboard-dict.json")
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() }
            val root = JSONObject(jsonStr)

            val meta = root.optJSONObject("meta")
            totalChars = meta?.optInt("totalChars", 0) ?: 0
            withSealCount = meta?.optInt("withSealCount", 0) ?: 0
            totalWords = meta?.optInt("totalWords", 0) ?: 0

            val cObj = root.getJSONObject("c")
            val cKeys = cObj.keys()
            while (cKeys.hasNext()) {
                val ch = cKeys.next()
                val arr = cObj.getJSONArray(ch)
                val hun = arr.optString(0, "")
                val swArr = if (!arr.isNull(1)) arr.optJSONArray(1) else null
                val swPage = swArr?.optInt(0)
                val swCell = swArr?.optInt(1)
                val sealHex = if (!arr.isNull(2)) arr.optString(2, null) else null
                val isEdu = arr.length() > 3 && arr.optInt(3, 0) == 1
                charMap[ch] = SealCharInfo(
                    hanja = ch,
                    hun = hun,
                    swPage = swPage,
                    swCell = swCell,
                    sealHex = sealHex,
                    isEdu = isEdu
                )
            }

            val yObj = root.getJSONObject("y")
            val yKeys = yObj.keys()
            while (yKeys.hasNext()) {
                val yin = yKeys.next()
                yinMap[yin] = yObj.getString(yin)
            }

            val wObj = root.getJSONObject("w")
            val wKeys = wObj.keys()
            while (wKeys.hasNext()) {
                val reading = wKeys.next()
                val arr = wObj.getJSONArray(reading)
                val list = ArrayList<Pair<String, String>>(arr.length())
                for (i in 0 until arr.length()) {
                    val item = arr.getJSONArray(i)
                    list.add(item.getString(0) to item.optString(1, ""))
                }
                wordMap[reading] = list
            }

            loaded = true
        }
    }

    fun getCharInfo(ch: String): SealCharInfo? = charMap[ch]

    fun isHangulSyllable(ch: Char): Boolean = ch.code in 0xAC00..0xD7A3

    fun isHanjaCodePoint(cp: Int): Boolean {
        return (cp in 0x3400..0x4DBF) ||
            (cp in 0x4E00..0x9FFF) ||
            (cp in 0xF900..0xFAFF) ||
            (cp in 0x20000..0x2FA1F)
    }

    fun splitCodePoints(str: String): List<String> {
        val out = ArrayList<String>(str.length)
        var i = 0
        while (i < str.length) {
            val cp = str.codePointAt(i)
            out.add(String(Character.toChars(cp)))
            i += Character.charCount(cp)
        }
        return out
    }

    /**
     * 커서 앞 문자열에서 단어(4~2자) + 마지막 1음절에 맞는 해서체 한자 후보를 반환합니다.
     */
    fun lookupCandidates(textBeforeCursor: String, onlyWithSeal: Boolean = true): List<HanjaCandidate> {
        if (!loaded || textBeforeCursor.isEmpty()) return emptyList()
        val lastChar = textBeforeCursor.last()
        if (!isHangulSyllable(lastChar)) return emptyList()

        val result = ArrayList<HanjaCandidate>()

        // 1) 4글자 -> 3글자 -> 2글자 단어(사자성어/낱말)
        for (len in 4 downTo 2) {
            if (textBeforeCursor.length < len) continue
            val chunk = textBeforeCursor.substring(textBeforeCursor.length - len)
            val matches = wordMap[chunk] ?: continue
            for ((hanjaWord, meaning) in matches) {
                val allHaveSeal = splitCodePoints(hanjaWord).all { c ->
                    charMap[c]?.hasSeal == true
                }
                result.add(
                    HanjaCandidate(
                        isWord = true,
                        hanja = hanjaWord,
                        reading = chunk,
                        hun = meaning,
                        replaceLen = len,
                        hasSeal = allHaveSeal,
                        isEdu = true
                    )
                )
            }
        }

        // 2) 마지막 1음절 한자 후보
        val singleStr = yinMap[lastChar.toString()] ?: return result
        for (ch in splitCodePoints(singleStr)) {
            val info = charMap[ch]
            val hasSeal = info?.hasSeal == true
            if (onlyWithSeal && !hasSeal) continue
            result.add(
                HanjaCandidate(
                    isWord = false,
                    hanja = ch,
                    reading = lastChar.toString(),
                    hun = info?.hun ?: "",
                    replaceLen = 1,
                    hasSeal = hasSeal,
                    isEdu = info?.isEdu == true
                )
            )
        }

        return result
    }

    /**
     * 해서체 한자 문자열을 유니코드 18.0 소전체 문자(U+3D000~)로 변환합니다.
     */
    fun toSealUnicode(hanjaText: String): String {
        val sb = StringBuilder()
        for (ch in splitCodePoints(hanjaText)) {
            val hex = charMap[ch]?.sealHex
            if (!hex.isNullOrEmpty()) {
                val cp = hex.toIntOrNull(16)
                if (cp != null) {
                    sb.append(String(Character.toChars(cp)))
                    continue
                }
            }
            sb.append(ch)
        }
        return sb.toString()
    }
}

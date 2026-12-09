package com.chamnongkkun.sojeonkeyboard

/**
 * 표준 두벌식 한글 조합기.
 * 자음/모음 입력을 받아 확정된 글자(committed)와 현재 조합 중인 글자(composing)를 반환합니다.
 */
class HangulAutomata {

    data class Result(
        val committed: String = "",
        val composing: String = ""
    )

    private var cho: Int = -1
    private var jung: Int = -1
    private var jong: Int = 0

    fun isComposing(): Boolean = cho != -1 || jung != -1

    fun currentComposing(): String {
        if (cho == -1 && jung == -1) return ""
        if (cho != -1 && jung == -1) return CHO[cho].toString()
        if (cho == -1 && jung != -1) return JUNG[jung].toString()
        val code = 0xAC00 + (cho * 21 + jung) * 28 + jong
        return code.toChar().toString()
    }

    fun flush(): String {
        val text = currentComposing()
        reset()
        return text
    }

    fun reset() {
        cho = -1
        jung = -1
        jong = 0
    }

    fun inputJamo(jamo: Char): Result {
        val isVowel = JUNG.indexOf(jamo) != -1
        return if (isVowel) inputVowel(jamo) else inputConsonant(jamo)
    }

    private fun inputConsonant(c: Char): Result {
        val choIdx = CHO.indexOf(c)
        if (choIdx == -1) {
            val prev = flush()
            return Result(committed = prev + c, composing = "")
        }

        // 1) 아무것도 조합 중이 아님 -> 초성 시작
        if (cho == -1 && jung == -1) {
            cho = choIdx
            return Result(composing = currentComposing())
        }

        // 2) 모음만 단독 조합 중 -> 확정 후 새 초성 시작
        if (cho == -1 && jung != -1) {
            val prev = flush()
            cho = choIdx
            return Result(committed = prev, composing = currentComposing())
        }

        // 3) 초성만 있음 -> 기존 초성 확정 후 새 초성
        if (cho != -1 && jung == -1) {
            val prev = flush()
            cho = choIdx
            return Result(committed = prev, composing = currentComposing())
        }

        // 4) 초성 + 중성 (종성 없음)
        if (jong == 0) {
            val jongIdx = JONG.indexOf(c)
            return if (jongIdx > 0) {
                jong = jongIdx
                Result(composing = currentComposing())
            } else {
                // ㄸ, ㅃ, ㅉ처럼 받침 불가 자음 -> 확정 후 새 초성
                val prev = flush()
                cho = choIdx
                Result(committed = prev, composing = currentComposing())
            }
        }

        // 5) 초성 + 중성 + 종성 -> 겹받침 시도
        val combinedJong = COMBINE_JONG[JONG[jong] to c]
        if (combinedJong != null) {
            jong = JONG.indexOf(combinedJong)
            return Result(composing = currentComposing())
        }

        // 겹받침 불가 -> 기존 음절 확정 후 새 초성 시작
        val prev = flush()
        cho = choIdx
        return Result(committed = prev, composing = currentComposing())
    }

    private fun inputVowel(v: Char): Result {
        val jungIdx = JUNG.indexOf(v)
        if (jungIdx == -1) {
            val prev = flush()
            return Result(committed = prev + v, composing = "")
        }

        // 1) 아무것도 조합 중이 아님 -> 단독 모음
        if (cho == -1 && jung == -1) {
            jung = jungIdx
            return Result(composing = currentComposing())
        }

        // 2) 모음만 단독 조합 중 -> 복합 모음 시도
        if (cho == -1 && jung != -1) {
            val combined = COMBINE_JUNG[JUNG[jung] to v]
            return if (combined != null) {
                jung = JUNG.indexOf(combined)
                Result(composing = currentComposing())
            } else {
                val prev = flush()
                jung = jungIdx
                Result(committed = prev, composing = currentComposing())
            }
        }

        // 3) 초성만 있음 -> 초성 + 중성 결합
        if (cho != -1 && jung == -1) {
            jung = jungIdx
            return Result(composing = currentComposing())
        }

        // 4) 초성 + 중성 (종성 없음) -> 복합 모음 시도
        if (jong == 0) {
            val combined = COMBINE_JUNG[JUNG[jung] to v]
            return if (combined != null) {
                jung = JUNG.indexOf(combined)
                Result(composing = currentComposing())
            } else {
                val prev = flush()
                jung = jungIdx
                Result(committed = prev, composing = currentComposing())
            }
        }

        // 5) 초성 + 중성 + 종성 -> 도깨비불 현상 (받침을 다음 글자 초성으로 이동)
        val currentJongChar = JONG[jong]
        val split = SPLIT_JONG[currentJongChar]
        return if (split != null) {
            // 겹받침 분리: 앞 받침만 남기고 뒷 받침을 다음 초성으로
            jong = JONG.indexOf(split.first)
            val prev = flush()
            cho = CHO.indexOf(split.second)
            jung = jungIdx
            Result(committed = prev, composing = currentComposing())
        } else {
            // 홑받침 이동
            jong = 0
            val prev = flush()
            cho = CHO.indexOf(currentJongChar)
            jung = jungIdx
            Result(committed = prev, composing = currentComposing())
        }
    }

    /**
     * 조합 중일 때 백스페이스 1단계 분해.
     * 조합 중이었으면 true(결과 composing 반영), 조합 중이 아니었으면 false(외부에서 1글자 삭제).
     */
    fun backspace(): Boolean {
        if (!isComposing()) return false

        // 1) 종성이 있으면 겹받침 -> 홑받침 -> 없음 순서로 분해
        if (jong > 0) {
            val split = SPLIT_JONG[JONG[jong]]
            jong = if (split != null) JONG.indexOf(split.first) else 0
            return true
        }

        // 2) 중성이 있으면 복합 모음 -> 기본 모음 -> 없음 순서로 분해
        if (jung != -1) {
            val split = SPLIT_JUNG[JUNG[jung]]
            jung = if (split != null) JUNG.indexOf(split.first) else -1
            return true
        }

        // 3) 초성만 남았으면 초기화
        cho = -1
        return true
    }

    companion object {
        private val CHO = charArrayOf(
            'ㄱ', 'ㄲ', 'ㄴ', 'ㄷ', 'ㄸ', 'ㄹ', 'ㅁ', 'ㅂ', 'ㅃ',
            'ㅅ', 'ㅆ', 'ㅇ', 'ㅈ', 'ㅉ', 'ㅊ', 'ㅋ', 'ㅌ', 'ㅍ', 'ㅎ'
        )
        private val JUNG = charArrayOf(
            'ㅏ', 'ㅐ', 'ㅑ', 'ㅒ', 'ㅓ', 'ㅔ', 'ㅕ', 'ㅖ', 'ㅗ', 'ㅘ', 'ㅙ',
            'ㅚ', 'ㅛ', 'ㅜ', 'ㅝ', 'ㅞ', 'ㅟ', 'ㅠ', 'ㅡ', 'ㅢ', 'ㅣ'
        )
        private val JONG = charArrayOf(
            '\u0000', 'ㄱ', 'ㄲ', 'ㄳ', 'ㄴ', 'ㄵ', 'ㄶ', 'ㄷ', 'ㄹ', 'ㄺ', 'ㄻ', 'ㄼ',
            'ㄽ', 'ㄾ', 'ㄿ', 'ㅀ', 'ㅁ', 'ㅂ', 'ㅄ', 'ㅅ', 'ㅆ', 'ㅇ', 'ㅈ', 'ㅊ',
            'ㅋ', 'ㅌ', 'ㅍ', 'ㅎ'
        )

        private val COMBINE_JUNG = mapOf(
            ('ㅗ' to 'ㅏ') to 'ㅘ',
            ('ㅗ' to 'ㅐ') to 'ㅙ',
            ('ㅗ' to 'ㅣ') to 'ㅚ',
            ('ㅜ' to 'ㅓ') to 'ㅝ',
            ('ㅜ' to 'ㅔ') to 'ㅞ',
            ('ㅜ' to 'ㅣ') to 'ㅟ',
            ('ㅡ' to 'ㅣ') to 'ㅢ'
        )
        private val SPLIT_JUNG = COMBINE_JUNG.entries.associate { (k, v) -> v to k }

        private val COMBINE_JONG = mapOf(
            ('ㄱ' to 'ㅅ') to 'ㄳ',
            ('ㄴ' to 'ㅈ') to 'ㄵ',
            ('ㄴ' to 'ㅎ') to 'ㄶ',
            ('ㄹ' to 'ㄱ') to 'ㄺ',
            ('ㄹ' to 'ㅁ') to 'ㄻ',
            ('ㄹ' to 'ㅂ') to 'ㄼ',
            ('ㄹ' to 'ㅅ') to 'ㄽ',
            ('ㄹ' to 'ㅌ') to 'ㄾ',
            ('ㄹ' to 'ㅍ') to 'ㄿ',
            ('ㄹ' to 'ㅎ') to 'ㅀ',
            ('ㅂ' to 'ㅅ') to 'ㅄ'
        )
        private val SPLIT_JONG = COMBINE_JONG.entries.associate { (k, v) -> v to k }
    }
}

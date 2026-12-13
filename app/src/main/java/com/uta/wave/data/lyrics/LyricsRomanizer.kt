package com.uta.wave.data.lyrics

import com.atilika.kuromoji.ipadic.Tokenizer
import com.github.promeg.pinyinhelper.Pinyin
import com.uta.wave.data.innertube.LyricLine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * 100% offline multi-script lyric romanizer / transliterator supporting:
 * Japanese (Kuromoji IPADIC Kanji + Kana), Chinese (TinyPinyin),
 * Korean (Hangul Jamo + contextual assimilation), Hindi (Devanagari),
 * Punjabi (Gurmukhi), and Cyrillic (Russian / Ukrainian / Serbian / Bulgarian).
 */
object LyricsRomanizer {

    private val kuromojiTokenizer: Tokenizer by lazy { Tokenizer() }

    private val KANA_ROMAJI_MAP: Map<String, String> = mapOf(
        "キャ" to "kya", "キュ" to "kyu", "キョ" to "kyo",
        "シャ" to "sha", "シュ" to "shu", "ショ" to "sho",
        "チャ" to "cha", "チュ" to "chu", "チョ" to "cho",
        "ニャ" to "nya", "ニュ" to "nyu", "ニョ" to "nyo",
        "ヒャ" to "hya", "ヒュ" to "hyu", "ヒョ" to "hyo",
        "ミャ" to "mya", "ミュ" to "myu", "ミョ" to "myo",
        "リャ" to "rya", "リュ" to "ryu", "リョ" to "ryo",
        "ギャ" to "gya", "ギュ" to "gyu", "ギョ" to "gyo",
        "ジャ" to "ja", "ジュ" to "ju", "ジョ" to "jo",
        "ヂャ" to "ja", "ヂュ" to "ju", "ヂョ" to "jo",
        "ビャ" to "bya", "ビュ" to "byu", "ビョ" to "byo",
        "ピャ" to "pya", "ピュ" to "pyu", "ピョ" to "pyo",
        "ア" to "a", "イ" to "i", "ウ" to "u", "エ" to "e", "オ" to "o",
        "カ" to "ka", "キ" to "ki", "ク" to "ku", "ケ" to "ke", "コ" to "ko",
        "サ" to "sa", "シ" to "shi", "ス" to "su", "セ" to "se", "ソ" to "so",
        "タ" to "ta", "チ" to "chi", "ツ" to "tsu", "テ" to "te", "ト" to "to",
        "ナ" to "na", "ニ" to "ni", "ヌ" to "nu", "ネ" to "ne", "ノ" to "no",
        "ハ" to "ha", "ヒ" to "hi", "フ" to "fu", "ヘ" to "he", "ホ" to "ho",
        "マ" to "ma", "ミ" to "mi", "ム" to "mu", "メ" to "me", "モ" to "mo",
        "ヤ" to "ya", "ユ" to "yu", "ヨ" to "yo",
        "ラ" to "ra", "リ" to "ri", "ル" to "ru", "レ" to "re", "ロ" to "ro",
        "ワ" to "wa", "ヲ" to "o", "ン" to "n",
        "ガ" to "ga", "ギ" to "gi", "グ" to "gu", "ゲ" to "ge", "ゴ" to "go",
        "ザ" to "za", "ジ" to "ji", "ズ" to "zu", "ゼ" to "ze", "ゾ" to "zo",
        "ダ" to "da", "ヂ" to "ji", "ヅ" to "zu", "デ" to "de", "ド" to "do",
        "バ" to "ba", "ビ" to "bi", "ブ" to "bu", "ベ" to "be", "ボ" to "bo",
        "パ" to "pa", "ピ" to "pi", "プ" to "pu", "ペ" to "pe", "ポ" to "po",
        "ヴァ" to "va", "ヴィ" to "vi", "ヴ" to "vu", "ヴェ" to "ve", "ヴォ" to "vo",
        "ファ" to "fa", "フィ" to "fi", "フェ" to "fe", "フォ" to "fo",
        "ティ" to "ti", "ディ" to "di", "ウェ" to "we", "ウォ" to "wo",
        "ー" to ""
    )

    private val HANGUL_CHO = mapOf(
        "ᄀ" to "g", "ᄁ" to "kk", "ᄂ" to "n", "ᄃ" to "d", "ᄄ" to "tt",
        "ᄅ" to "r", "ᄆ" to "m", "ᄇ" to "b", "ᄈ" to "pp", "ᄉ" to "s",
        "ᄊ" to "ss", "ᄋ" to "", "ᄌ" to "j", "ᄍ" to "jj", "ᄎ" to "ch",
        "ᄏ" to "k", "ᄐ" to "t", "ᄑ" to "p", "ᄒ" to "h"
    )

    private val HANGUL_JUNG = mapOf(
        "ᅡ" to "a", "ᅢ" to "ae", "ᅣ" to "ya", "ᅤ" to "yae", "ᅥ" to "eo",
        "ᅦ" to "e", "ᅧ" to "yeo", "ᅨ" to "ye", "ᅩ" to "o", "ᅪ" to "wa",
        "ᅫ" to "wae", "ᅬ" to "oe", "ᅭ" to "yo", "ᅮ" to "u", "ᅯ" to "wo",
        "ᅰ" to "we", "ᅱ" to "wi", "ᅲ" to "yu", "ᅳ" to "eu", "ᅴ" to "eui",
        "ᅵ" to "i"
    )

    private val HANGUL_JONG = mapOf(
        "ᆨ" to "k", "ᆨᄋ" to "g", "ᆨᄂ" to "ngn", "ᆨᄅ" to "ngn", "ᆨᄆ" to "ngm", "ᆨᄒ" to "kh",
        "ᆩ" to "kk", "ᆩᄋ" to "kg", "ᆩᄂ" to "ngn", "ᆩᄅ" to "ngn", "ᆩᄆ" to "ngm", "ᆩᄒ" to "kh",
        "ᆪ" to "k", "ᆪᄋ" to "ks", "ᆪᄂ" to "ngn", "ᆪᄅ" to "ngn", "ᆪᄆ" to "ngm", "ᆪᄒ" to "kch",
        "ᆫ" to "n", "ᆫᄅ" to "ll",
        "ᆬ" to "n", "ᆬᄋ" to "nj", "ᆬᄂ" to "nn", "ᆬᄅ" to "nn", "ᆬᄆ" to "nm", "ᆬᄒ" to "nch",
        "ᆭ" to "n", "ᆭᄋ" to "nh", "ᆭᄅ" to "nn",
        "ᆮ" to "t", "ᆮᄋ" to "d", "ᆮᄂ" to "nn", "ᆮᄅ" to "nn", "ᆮᄆ" to "nm", "ᆮᄒ" to "th",
        "ᆯ" to "l", "ᆯᄋ" to "r", "ᆯᄂ" to "ll", "ᆯᄅ" to "ll",
        "ᆰ" to "k", "ᆰᄋ" to "lg", "ᆰᄂ" to "ngn", "ᆰᄅ" to "ngn", "ᆰᄆ" to "ngm", "ᆰᄒ" to "lkh",
        "ᆱ" to "m", "ᆱᄋ" to "lm", "ᆱᄂ" to "mn", "ᆱᄅ" to "mn", "ᆱᄆ" to "mm", "ᆱᄒ" to "lmh",
        "ᆲ" to "p", "ᆲᄋ" to "lb", "ᆲᄂ" to "mn", "ᆲᄅ" to "mn", "ᆲᄆ" to "mm", "ᆲᄒ" to "lph",
        "ᆳ" to "t", "ᆳᄋ" to "ls", "ᆳᄂ" to "nn", "ᆳᄅ" to "nn", "ᆳᄆ" to "nm", "ᆳᄒ" to "lsh",
        "ᆴ" to "t", "ᆴᄋ" to "lt", "ᆴᄂ" to "nn", "ᆴᄅ" to "nn", "ᆴᄆ" to "nm", "ᆴᄒ" to "lth",
        "ᆵ" to "p", "ᆵᄋ" to "lp", "ᆵᄂ" to "mn", "ᆵᄅ" to "mn", "ᆵᄆ" to "mm", "ᆵᄒ" to "lph",
        "ᆶ" to "l", "ᆶᄋ" to "lh", "ᆶᄂ" to "ll", "ᆶᄅ" to "ll", "ᆶᄆ" to "lm", "ᆶᄒ" to "lh",
        "ᆷ" to "m", "ᆷᄅ" to "mn",
        "ᆸ" to "p", "ᆸᄋ" to "b", "ᆸᄂ" to "mn", "ᆸᄅ" to "mn", "ᆸᄆ" to "mm", "ᆸᄒ" to "ph",
        "ᆹ" to "p", "ᆹᄋ" to "ps", "ᆹᄂ" to "mn", "ᆹᄅ" to "mn", "ᆹᄆ" to "mm", "ᆹᄒ" to "psh",
        "ᆺ" to "t", "ᆺᄋ" to "s", "ᆺᄂ" to "nn", "ᆺᄅ" to "nn", "ᆺᄆ" to "nm", "ᆺᄒ" to "sh",
        "ᆻ" to "t", "ᆻᄋ" to "ss", "ᆻᄂ" to "tn", "ᆻᄅ" to "tn", "ᆻᄆ" to "nm", "ᆻᄒ" to "th",
        "ᆼ" to "ng",
        "ᆽ" to "t", "ᆽᄋ" to "j", "ᆽᄂ" to "nn", "ᆽᄅ" to "nn", "ᆽᄆ" to "nm", "ᆽᄒ" to "ch",
        "ᆾ" to "t", "ᆾᄋ" to "ch", "ᆾᄂ" to "nn", "ᆾᄅ" to "nn", "ᆾᄆ" to "nm", "ᆾᄒ" to "ch",
        "ᆿ" to "k", "ᆿᄋ" to "k", "ᆿᄂ" to "ngn", "ᆿᄅ" to "ngn", "ᆿᄆ" to "ngm", "ᆿᄒ" to "kh",
        "ᇀ" to "t", "ᇀᄋ" to "t", "ᇀᄂ" to "nn", "ᇀᄅ" to "nn", "ᇀᄆ" to "nm", "ᇀᄒ" to "th",
        "ᇁ" to "p", "ᇁᄋ" to "p", "ᇁᄂ" to "mn", "ᇁᄅ" to "mn", "ᇁᄆ" to "mm", "ᇁᄒ" to "ph",
        "ᇂ" to "t", "ᇂᄋ" to "h", "ᇂᄂ" to "nn", "ᇂᄅ" to "nn", "ᇂᄆ" to "mm", "ᇂᄒ" to "t", "ᇂᄀ" to "k"
    )

    private val DEVANAGARI_ROMAJI_MAP: Map<String, String> = mapOf(
        "अ" to "a", "आ" to "aa", "इ" to "i", "ई" to "ee", "उ" to "u", "ऊ" to "oo",
        "ऋ" to "ri", "ए" to "e", "ऐ" to "ai", "ओ" to "o", "औ" to "au",
        "क" to "k", "ख" to "kh", "ग" to "g", "घ" to "gh", "ङ" to "ng",
        "च" to "ch", "छ" to "chh", "ज" to "j", "झ" to "jh", "ञ" to "ny",
        "ट" to "t", "ठ" to "th", "ड" to "d", "ढ" to "dh", "ण" to "n",
        "त" to "t", "थ" to "th", "द" to "d", "ध" to "dh", "न" to "n",
        "प" to "p", "फ" to "ph", "ब" to "b", "भ" to "bh", "म" to "m",
        "य" to "y", "र" to "r", "ल" to "l", "व" to "v",
        "श" to "sh", "ष" to "sh", "स" to "s", "ह" to "h",
        "क्ष" to "ksh", "त्र" to "tr", "ज्ञ" to "gy", "श्र" to "shr",
        "ा" to "aa", "ि" to "i", "ी" to "ee", "ु" to "u", "ू" to "oo",
        "ृ" to "ri", "े" to "e", "ै" to "ai", "ो" to "o", "ौ" to "au",
        "ं" to "n", "ः" to "h", "ँ" to "n", "़" to "", "्" to "",
        "०" to "0", "१" to "1", "२" to "2", "३" to "3", "४" to "4",
        "५" to "5", "६" to "6", "७" to "7", "८" to "8", "९" to "9",
        "ॐ" to "Om", "ऽ" to "",
        "क़" to "q", "ख़" to "kh", "ग़" to "g", "ज़" to "z", "ड़" to "r", "ढ़" to "rh", "फ़" to "f", "य़" to "y",
        "क\u093C" to "q", "ख\u093C" to "kh", "ग\u093C" to "g", "ज\u093C" to "z",
        "ड\u093C" to "r", "ढ\u093C" to "rh", "फ\u093C" to "f", "य\u093C" to "y"
    )

    private val GURMUKHI_ROMAJI_MAP: Map<String, String> = mapOf(
        "ੳ" to "o", "ਅ" to "a", "ੲ" to "e", "ਸ" to "s", "ਹ" to "h",
        "ਕ" to "k", "ਖ" to "kh", "ਗ" to "g", "ਘ" to "gh", "ਙ" to "ng",
        "ਚ" to "ch", "ਛ" to "chh", "ਜ" to "j", "ਝ" to "jh", "ਞ" to "ny",
        "ਟ" to "t", "ਠ" to "th", "ड" to "d", "ਡ" to "d", "ਢ" to "dh", "ਣ" to "n",
        "ਤ" to "t", "ਥ" to "th", "ਦ" to "d", "ਧ" to "dh", "ਨ" to "n",
        "ਪ" to "p", "ਫ" to "ph", "ਬ" to "b", "ਭ" to "bh", "ਮ" to "m",
        "ਯ" to "y", "ਰ" to "r", "ਲ" to "l", "ਵ" to "v", "ੜ" to "r",
        "ਸ਼" to "sh", "ਖ਼" to "kh", "ਗ਼" to "g", "ਜ਼" to "z", "ਫ਼" to "f", "ਲ਼" to "l",
        "ਾ" to "aa", "ਿ" to "i", "ੀ" to "ee", "ੁ" to "u", "ੂ" to "oo",
        "ੇ" to "e", "ੈ" to "ai", "ੋ" to "o", "ੌ" to "au",
        "ੰ" to "n", "ਂ" to "n", "ੱ" to "", "੍" to "", "਼" to "", "ੴ" to "Ek Onkar",
        "੦" to "0", "੧" to "1", "੨" to "2", "੩" to "3", "੪" to "4",
        "੫" to "5", "੬" to "6", "੭" to "7", "੮" to "8", "੯" to "9"
    )

    private val CYRILLIC_BASE_MAP: Map<String, String> = mapOf(
        "А" to "A", "Б" to "B", "В" to "V", "Г" to "G", "Ґ" to "G", "Д" to "D",
        "Ѓ" to "Gj", "Ђ" to "Đ", "Е" to "E", "Ё" to "Yo", "Є" to "Ye", "Ж" to "Zh",
        "З" to "Z", "Ѕ" to "Dz", "И" to "I", "І" to "I", "Ї" to "Yi", "Й" to "Y",
        "Ј" to "J", "К" to "K", "Л" to "L", "Љ" to "Lj", "М" to "M", "Н" to "N",
        "Њ" to "Nj", "О" to "O", "П" to "P", "Р" to "R", "С" to "S", "Т" to "T",
        "Ћ" to "Ć", "У" to "U", "Ў" to "W", "Ф" to "F", "Х" to "Kh", "Ц" to "Ts",
        "Ч" to "Ch", "Џ" to "Dž", "Ш" to "Sh", "Щ" to "Shch", "Ъ" to "", "Ы" to "Y",
        "Ь" to "", "Э" to "E", "Ю" to "Yu", "Я" to "Ya", "Ќ" to "Kj",
        "а" to "a", "б" to "b", "в" to "v", "г" to "g", "ґ" to "g", "д" to "d",
        "ѓ" to "gj", "ђ" to "đ", "е" to "e", "ё" to "yo", "є" to "ye", "ж" to "zh",
        "з" to "z", "ѕ" to "dz", "и" to "i", "і" to "i", "ї" to "yi", "й" to "y",
        "ј" to "j", "к" to "k", "л" to "l", "љ" to "lj", "м" to "m", "н" to "n",
        "њ" to "nj", "о" to "o", "п" to "p", "р" to "r", "с" to "s", "т" to "t",
        "ћ" to "ć", "у" to "u", "ў" to "w", "ф" to "f", "х" to "kh", "ц" to "ts",
        "ч" to "ch", "џ" to "dž", "ш" to "sh", "щ" to "shch", "ъ" to "", "ы" to "y",
        "ь" to "", "э" to "e", "ю" to "yu", "я" to "ya", "ќ" to "kj"
    )

    private val UKRAINIAN_OVERRIDES = mapOf("Г" to "H", "г" to "h", "И" to "Y", "и" to "y")
    private val RUSSIAN_TRIGRAPHS = mapOf("ого" to "ovo", "Ого" to "Ovo", "его" to "evo", "Его" to "Evo")
    private val WORD_TOKEN_SPLIT = Regex("((?<=\\s|[.,!?;:])|(?=\\s|[.,!?;:]))")

    fun isJapanese(text: String): Boolean = text.any { ch ->
        (ch in '\u3040'..'\u309F') || (ch in '\u30A0'..'\u30FF') || (ch in '\u4E00'..'\u9FFF')
    }

    fun isChinese(text: String): Boolean {
        if (text.isEmpty()) return false
        val hanCount = text.count { it in '\u4E00'..'\u9FFF' }
        val kanaCount = text.count { (it in '\u3040'..'\u309F') || (it in '\u30A0'..'\u30FF') }
        return hanCount > 0 && (kanaCount.toDouble() / text.length.toDouble()) < 0.1
    }

    fun isKorean(text: String): Boolean = text.any { it in '\uAC00'..'\uD7A3' }

    fun isHindi(text: String): Boolean = text.any { it in '\u0900'..'\u097F' }

    fun isPunjabi(text: String): Boolean = text.any { it in '\u0A00'..'\u0A7F' }

    fun isCyrillic(text: String): Boolean = text.any { it in '\u0400'..'\u04FF' }

    fun romanizeJapanese(text: String): String {
        val tokens = kuromojiTokenizer.tokenize(text)
        val out = tokens.mapIndexed { index, token ->
            val currentReading = if (token.reading.isNullOrEmpty() || token.reading == "*") {
                hiraganaToKatakana(token.surface)
            } else {
                token.reading
            }
            val nextReading = if (index + 1 < tokens.size) {
                tokens[index + 1].reading?.takeIf { it.isNotEmpty() && it != "*" }
                    ?: hiraganaToKatakana(tokens[index + 1].surface)
            } else {
                null
            }
            katakanaToRomaji(currentReading, nextReading)
        }
        return out.joinToString(" ")
            .replace(Regex("\\s+([,.!?;:])"), "$1")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun hiraganaToKatakana(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            if (ch in '\u3041'..'\u3096') {
                sb.append((ch.code + 0x60).toChar())
            } else {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    internal fun katakanaToRomaji(katakana: String?, nextKatakana: String? = null): String {
        if (katakana.isNullOrEmpty()) return ""
        val sb = StringBuilder(katakana.length)
        var i = 0
        val n = katakana.length
        while (i < n) {
            var consumed = false
            if (i + 1 < n) {
                val pair = katakana.substring(i, i + 2)
                val mapped = KANA_ROMAJI_MAP[pair]
                if (mapped != null) {
                    sb.append(mapped)
                    i += 2
                    consumed = true
                }
            }
            if (!consumed && katakana[i] == 'ッ') {
                val peekChar = if (i + 1 < n) katakana[i + 1] else nextKatakana?.firstOrNull()
                if (peekChar != null) {
                    val peekRomaji = KANA_ROMAJI_MAP[peekChar.toString()]?.firstOrNull()?.toString()
                    if (!peekRomaji.isNullOrEmpty()) {
                        sb.append(peekRomaji.lowercase(Locale.ROOT))
                    }
                }
                i++
                consumed = true
            }
            if (!consumed) {
                val one = katakana[i].toString()
                sb.append(KANA_ROMAJI_MAP[one] ?: one)
                i++
            }
        }
        return sb.toString().lowercase(Locale.ROOT)
    }

    fun romanizeChinese(text: String): String {
        if (text.isBlank()) return ""
        val sb = StringBuilder(text.length * 2)
        for (ch in text) {
            if (ch in '\u4E00'..'\u9FFF') {
                sb.append(Pinyin.toPinyin(ch).lowercase(Locale.ROOT)).append(' ')
            } else {
                sb.append(ch)
            }
        }
        return sb.toString()
            .replace(Regex("\\s+([,.!?;:])"), "$1")
            .replace(Regex("\\s+([，。！？；：、（）《》〈〉【】『』「」])"), "$1")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    fun romanizeKorean(text: String): String {
        val sb = StringBuilder()
        var prevFinal: String? = null
        for (ch in text) {
            if (ch in '\uAC00'..'\uD7A3') {
                val sylIdx = ch.code - 0xAC00
                val choIdx = sylIdx / (21 * 28)
                val jungIdx = (sylIdx % (21 * 28)) / 28
                val jongIdx = sylIdx % 28

                val choChar = (0x1100 + choIdx).toChar().toString()
                val jungChar = (0x1161 + jungIdx).toChar().toString()
                val jongChar = if (jongIdx == 0) null else (0x11A7 + jongIdx).toChar().toString()

                if (prevFinal != null) {
                    val merged = HANGUL_JONG[prevFinal + choChar] ?: HANGUL_JONG[prevFinal] ?: prevFinal
                    sb.append(merged)
                }
                val cho = HANGUL_CHO[choChar] ?: choChar
                val jung = HANGUL_JUNG[jungChar] ?: jungChar
                sb.append(cho).append(jung)
                prevFinal = jongChar
            } else {
                if (prevFinal != null) {
                    sb.append(HANGUL_JONG[prevFinal] ?: prevFinal)
                    prevFinal = null
                }
                sb.append(ch)
            }
        }
        if (prevFinal != null) {
            sb.append(HANGUL_JONG[prevFinal] ?: prevFinal)
        }
        return sb.toString()
    }

    fun romanizeHindi(text: String): String {
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            var consumed = false
            if (i + 1 < text.length) {
                val two = text.substring(i, i + 2)
                val mapped = DEVANAGARI_ROMAJI_MAP[two]
                if (mapped != null) {
                    sb.append(mapped)
                    i += 2
                    consumed = true
                }
            }
            if (!consumed) {
                val one = text[i].toString()
                sb.append(DEVANAGARI_ROMAJI_MAP[one] ?: one)
                i++
            }
        }
        return sb.toString()
    }

    fun romanizePunjabi(text: String): String {
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (ch == '\u0A71') {
                if (i + 1 < text.length) {
                    val nextMapped = GURMUKHI_ROMAJI_MAP[text[i + 1].toString()]
                    if (!nextMapped.isNullOrEmpty()) sb.append(nextMapped[0])
                }
                i++
                continue
            }
            var consumed = false
            if (i + 1 < text.length) {
                val two = text.substring(i, i + 2)
                val mapped = GURMUKHI_ROMAJI_MAP[two]
                if (mapped != null) {
                    sb.append(mapped)
                    i += 2
                    consumed = true
                }
            }
            if (!consumed) {
                val one = ch.toString()
                sb.append(GURMUKHI_ROMAJI_MAP[one] ?: one)
                i++
            }
        }
        return sb.toString()
    }

    fun romanizeCyrillic(text: String): String {
        val hasUkrainian = text.any { it in "ІіЇїЄєҐґ" }
        val sb = StringBuilder(text.length)
        val tokens = text.split(WORD_TOKEN_SPLIT).filter { it.isNotEmpty() }
        for (word in tokens) {
            if (word.isBlank() || word.matches(Regex("[.,!?;:]"))) {
                sb.append(word)
                continue
            }
            var i = 0
            while (i < word.length) {
                if (!hasUkrainian && i + 2 < word.length) {
                    val tri = word.substring(i, i + 3)
                    val mappedTri = RUSSIAN_TRIGRAPHS[tri]
                    if (mappedTri != null) {
                        sb.append(mappedTri)
                        i += 3
                        continue
                    }
                }
                val ch = word[i].toString()
                if (!hasUkrainian && (ch == "е" || ch == "Е") && i == 0) {
                    sb.append(if (ch == "е") "ye" else "Ye")
                } else if (hasUkrainian && UKRAINIAN_OVERRIDES.containsKey(ch)) {
                    sb.append(UKRAINIAN_OVERRIDES[ch])
                } else {
                    sb.append(CYRILLIC_BASE_MAP[ch] ?: ch)
                }
                i++
            }
        }
        return sb.toString()
    }

    fun romanizeLine(text: String): String? {
        if (text.isBlank()) return null
        val out = when {
            isKorean(text) -> romanizeKorean(text)
            isChinese(text) -> romanizeChinese(text)
            isJapanese(text) -> romanizeJapanese(text)
            isHindi(text) -> romanizeHindi(text)
            isPunjabi(text) -> romanizePunjabi(text)
            isCyrillic(text) -> romanizeCyrillic(text)
            else -> return null
        }.trim()
        return out.takeIf { it.isNotBlank() && it != text.trim() }
    }

    suspend fun romanizeLines(lines: List<LyricLine>): List<LyricLine> = withContext(Dispatchers.Default) {
        lines.map { line ->
            val rom = romanizeLine(line.text)
            if (rom != null) line.copy(romanizedText = rom) else line
        }
    }
}

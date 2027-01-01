package com.music.nightingale.data.lyrics

import java.io.ByteArrayInputStream
import java.util.Base64
import java.util.zip.InflaterInputStream

/**
 * Multi-format word-by-word and line-by-line lyric parsers ported from NeriPlayer & MonsterMusic,
 * producing native 夜莺音乐 [LyricLine] / [LyricWord] objects so they animate with 夜莺音乐's
 * Apple Music handover curve, word-rise, blur falloff, and glow aesthetics.
 *
 * Supported formats:
 * - Netease YRC: `[start,dur](wordStart,wordDur,0)word`
 * - Kugou KRC: XOR + zlib encrypted word-by-word format
 * - Enhanced LRC: `[mm:ss.xx]<mm:ss.xx>word`
 * - Standard LRC: `[mm:ss.xx]line`
 * - SRT & WebVTT: `00:00:01,200 --> 00:00:04,500` / `00:01.200 --> 00:04.500`
 */
object NeriLyricParsers {

    private val YRC_LINE_REGEX = Regex("""^\[(\d+),\s*(\d+)](.*)$""")
    private val YRC_WORD_REGEX = Regex("""\((\d+),\s*(\d+),\s*\d+\)([^(]*)""")
    private val LRC_TIME_REGEX = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")
    private val ENHANCED_WORD_REGEX = Regex("""<(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?>([^<\n\r]*)""")
    private val SRT_VTT_TIME_REGEX = Regex(
        """(?:(\d{1,2}):)?(\d{2}):(\d{2})[.,](\d{1,3})\s*-->\s*(?:(\d{1,2}):)?(\d{2}):(\d{2})[.,](\d{1,3})""",
    )
    private val KRC_LINE_REGEX = Regex("""^\[(\d+),\s*(\d+)](.*)$""")
    private val KRC_WORD_REGEX = Regex("""<(\d+),\s*(\d+),\s*[-\d]+>([^<\n\r]*)""")
    private val KUGOU_KRC_KEY = byteArrayOf(
        0x40, 0x47, 0x61, 0x77, 0x5e, 0x32, 0x74, 0x47,
        0x51, 0x36, 0x31, 0x2d, 0xce.toByte(), 0xd2.toByte(), 0x6e, 0x69,
    )

    fun parseAuto(raw: String, translationRaw: String? = null): List<LyricLine> {
        val text = raw.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n').trim()
        if (text.isBlank()) return emptyList()

        val primary = when {
            isTtml(text) -> TtmlLyrics.parse(text)
            isYrc(text) -> parseYrc(text)
            isKrcText(text) -> parseKrcText(text)
            isSrtOrVtt(text) -> parseSrtOrVtt(text)
            isInlineBracketWordLrc(text) -> parseInlineBracketWordLrc(text)
            else -> parseLrcOrEnhanced(text)
        }
        if (primary.isEmpty()) return emptyList()

        val translated = translationRaw?.takeIf { it.isNotBlank() }?.let { parseLrcOrEnhanced(it) }
            .orEmpty()
        return if (translated.isNotEmpty()) mergeTranslations(primary, translated) else primary
    }

    fun isTtml(text: String): Boolean =
        text.contains("<tt", ignoreCase = true) && text.contains("<p", ignoreCase = true)

    fun isYrc(text: String): Boolean =
        text.lineSequence().take(40).any { YRC_LINE_REGEX.matches(it.trim()) && YRC_WORD_REGEX.containsMatchIn(it) }

    fun isKrcText(text: String): Boolean =
        text.lineSequence().take(40).any { KRC_LINE_REGEX.matches(it.trim()) && KRC_WORD_REGEX.containsMatchIn(it) }

    /** Detects `[00:12.34]你[00:12.56]好[00:12.89]吗` inline-bracket word-by-word LRC. */
    fun isInlineBracketWordLrc(text: String): Boolean =
        text.lineSequence().take(40).any { rawLine ->
            val stamps = LRC_TIME_REGEX.findAll(rawLine).toList()
            stamps.size >= 2 && stamps.zipWithNext().any { (a, b) ->
                rawLine.substring(a.range.last + 1, b.range.first).isNotBlank()
            }
        }

    fun parseKrcText(krcText: String): List<LyricLine> = buildList {
        krcText.lineSequence().forEach { rawLine ->
            val m = KRC_LINE_REGEX.matchEntire(rawLine.trim()) ?: return@forEach
            val lineStart = m.groupValues[1].toLongOrNull() ?: return@forEach
            val lineDur = m.groupValues[2].toLongOrNull() ?: 0L
            val words = KRC_WORD_REGEX.findAll(m.groupValues[3]).mapNotNull { wm ->
                val wOff = wm.groupValues[1].toLongOrNull() ?: return@mapNotNull null
                val wDur = wm.groupValues[2].toLongOrNull() ?: 0L
                val wText = wm.groupValues[3]
                if (wText.isEmpty()) null else LyricWord(lineStart + wOff, lineStart + wOff + maxOf(20L, wDur), wText)
            }.toList()
            val text = words.joinToString("") { it.text }.trim()
            if (text.isNotBlank() && !isCreditLine(text)) {
                add(LyricLine(timeMs = lineStart, text = text, words = words, sungUntilMs = (lineStart + lineDur).takeIf { lineDur > 0 }))
            }
        }
    }.sortedBy { it.timeMs }

    fun parseInlineBracketWordLrc(lrc: String): List<LyricLine> = buildList {
        lrc.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isBlank()) return@forEach
            val stamps = LRC_TIME_REGEX.findAll(line).toList()
            if (stamps.isEmpty()) return@forEach
            val hasInlineText = stamps.size >= 2 && stamps.zipWithNext().any { (a, b) ->
                line.substring(a.range.last + 1, b.range.first).isNotBlank()
            }
            if (hasInlineText) {
                val words = buildList {
                    for (idx in stamps.indices) {
                        val cur = stamps[idx]
                        val next = stamps.getOrNull(idx + 1)
                        val segText = if (next != null) {
                            line.substring(cur.range.last + 1, next.range.first)
                        } else {
                            line.substring(cur.range.last + 1)
                        }
                        if (segText.isEmpty()) continue
                        val startMs = toMillis(cur.groupValues[1], cur.groupValues[2], cur.groupValues[3])
                        val endMs = if (next != null) {
                            maxOf(startMs + 25L, toMillis(next.groupValues[1], next.groupValues[2], next.groupValues[3]))
                        } else {
                            startMs + 350L
                        }
                        add(LyricWord(startMs = startMs, endMs = endMs, text = segText))
                    }
                }
                val fullText = words.joinToString("") { it.text }.trim()
                val firstStart = words.firstOrNull()?.startMs
                    ?: toMillis(stamps.first().groupValues[1], stamps.first().groupValues[2], stamps.first().groupValues[3])
                if (fullText.isNotBlank() && !isCreditLine(fullText)) {
                    add(LyricLine(timeMs = firstStart, text = fullText, words = words, sungUntilMs = words.lastOrNull()?.endMs))
                }
            } else {
                // Fall back to standard LRC for non-inline lines in the same file
                addAll(parseLrcOrEnhanced(line))
            }
        }
    }.sortedBy { it.timeMs }

    fun isSrtOrVtt(text: String): Boolean =
        text.startsWith("WEBVTT", ignoreCase = true) ||
            text.lineSequence().take(25).any { SRT_VTT_TIME_REGEX.containsMatchIn(it) }

    fun parseYrc(yrc: String): List<LyricLine> = buildList {
        yrc.lineSequence().forEach { rawLine ->
            val trimmed = rawLine.trim()
            val match = YRC_LINE_REGEX.matchEntire(trimmed) ?: return@forEach
            val lineStart = match.groupValues[1].toLongOrNull() ?: return@forEach
            val lineDur = match.groupValues[2].toLongOrNull() ?: 0L
            val body = match.groupValues[3]
            val words = buildList {
                YRC_WORD_REGEX.findAll(body).forEach { wm ->
                    val wStart = wm.groupValues[1].toLongOrNull() ?: return@forEach
                    val wDur = wm.groupValues[2].toLongOrNull() ?: 0L
                    val wText = wm.groupValues[3]
                    if (wText.isNotEmpty()) {
                        add(LyricWord(startMs = wStart, endMs = maxOf(wStart + 20L, wStart + wDur), text = wText))
                    }
                }
            }
            val fullText = if (words.isNotEmpty()) words.joinToString("") { it.text }.trim() else body.trim()
            if (fullText.isNotBlank() && !isCreditLine(fullText)) {
                add(
                    LyricLine(
                        timeMs = lineStart,
                        text = fullText,
                        words = words,
                        sungUntilMs = (lineStart + lineDur).takeIf { lineDur > 0L },
                    ),
                )
            }
        }
    }.sortedBy { it.timeMs }

    fun parseLrcOrEnhanced(lrc: String): List<LyricLine> {
        val out = mutableListOf<LyricLine>()
        lrc.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isBlank()) return@forEach
            val timestamps = LRC_TIME_REGEX.findAll(line).toList()
            if (timestamps.isEmpty()) return@forEach
            val body = line.substring(timestamps.last().range.last + 1).trim()
            if (body.isBlank() || isCreditLine(body)) return@forEach

            val wordMatches = ENHANCED_WORD_REGEX.findAll(body).toList()
            for (ts in timestamps) {
                val startMs = toMillis(ts.groupValues[1], ts.groupValues[2], ts.groupValues[3])
                if (wordMatches.isNotEmpty()) {
                    val words = wordMatches.mapIndexedNotNull { idx, wm ->
                        val wStart = toMillis(wm.groupValues[1], wm.groupValues[2], wm.groupValues[3])
                        val nextStart = wordMatches.getOrNull(idx + 1)
                            ?.let { toMillis(it.groupValues[1], it.groupValues[2], it.groupValues[3]) }
                            ?: (wStart + 350L)
                        val wText = wm.groupValues[4]
                        if (wText.isEmpty()) null else LyricWord(wStart, maxOf(wStart + 30L, nextStart), wText)
                    }
                    val fullText = words.joinToString("") { it.text }.trim()
                    if (fullText.isNotBlank()) {
                        out.add(LyricLine(timeMs = startMs, text = fullText, words = words))
                    }
                } else {
                    out.add(LyricLine(timeMs = startMs, text = body))
                }
            }
        }
        return out.sortedBy { it.timeMs }
    }

    /** MonsterMusic-compatible SRT & WebVTT timed subtitle parser. */
    fun parseSrtOrVtt(raw: String): List<LyricLine> {
        val lines = raw.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n').lines()
        val out = mutableListOf<LyricLine>()
        var i = 0
        while (i < lines.size) {
            val match = SRT_VTT_TIME_REGEX.find(lines[i])
            if (match != null) {
                val startMs = hmsToMillis(match.groupValues[1], match.groupValues[2], match.groupValues[3], match.groupValues[4])
                val endMs = hmsToMillis(match.groupValues[5], match.groupValues[6], match.groupValues[7], match.groupValues[8])
                i++
                val textLines = mutableListOf<String>()
                while (i < lines.size && lines[i].isNotBlank()) {
                    val cleaned = lines[i].replace(Regex("<[^>]+>"), "").trim()
                    if (cleaned.isNotBlank()) textLines.add(cleaned)
                    i++
                }
                val content = textLines.joinToString(" ").trim()
                if (content.isNotBlank()) {
                    out.add(LyricLine(timeMs = startMs, text = content, sungUntilMs = maxOf(startMs + 200L, endMs)))
                }
            } else {
                i++
            }
        }
        return out.sortedBy { it.timeMs }
    }

    /** Decrypts Kugou Base64-encoded KRC binary payload into word-synced [LyricLine]s. */
    fun parseKugouKrcBase64(base64Content: String): List<LyricLine> {
        val encrypted = runCatching { Base64.getDecoder().decode(base64Content) }.getOrNull() ?: return emptyList()
        if (encrypted.size <= 4) return emptyList()
        val payload = encrypted.copyOfRange(4, encrypted.size)
        val xored = ByteArray(payload.size) { idx ->
            (payload[idx].toInt() xor KUGOU_KRC_KEY[idx % KUGOU_KRC_KEY.size].toInt()).toByte()
        }
        val krcText = runCatching {
            InflaterInputStream(ByteArrayInputStream(xored)).use { it.readBytes().toString(Charsets.UTF_8) }
        }.getOrNull() ?: return emptyList()

        return buildList {
            krcText.lineSequence().forEach { rawLine ->
                val m = KRC_LINE_REGEX.matchEntire(rawLine.trim()) ?: return@forEach
                val lineStart = m.groupValues[1].toLongOrNull() ?: return@forEach
                val lineDur = m.groupValues[2].toLongOrNull() ?: 0L
                val words = KRC_WORD_REGEX.findAll(m.groupValues[3]).mapNotNull { wm ->
                    val wOff = wm.groupValues[1].toLongOrNull() ?: return@mapNotNull null
                    val wDur = wm.groupValues[2].toLongOrNull() ?: 0L
                    val wText = wm.groupValues[3]
                    if (wText.isEmpty()) null else LyricWord(lineStart + wOff, lineStart + wOff + maxOf(20L, wDur), wText)
                }.toList()
                val text = words.joinToString("") { it.text }.trim()
                if (text.isNotBlank() && !isCreditLine(text)) {
                    add(LyricLine(timeMs = lineStart, text = text, words = words, sungUntilMs = (lineStart + lineDur).takeIf { lineDur > 0 }))
                }
            }
        }.sortedBy { it.timeMs }
    }

    /**
     * NeriPlayer interval-overlap bilingual translation matcher: attaches matching translated text
     * cleanly as a secondary [LyricLine.background] display line when no backing vocal exists.
     */
    fun mergeTranslations(primary: List<LyricLine>, translations: List<LyricLine>): List<LyricLine> {
        if (translations.isEmpty()) return primary
        return primary.map { line ->
            val match = translations.minByOrNull { kotlin.math.abs(it.timeMs - line.timeMs) }
                ?.takeIf { kotlin.math.abs(it.timeMs - line.timeMs) <= 650L && it.text != "//" }
            if (match != null && line.background == null && match.text != line.text) {
                line.copy(
                    background = LyricLine(
                        timeMs = line.timeMs,
                        text = match.text,
                        sungUntilMs = line.sungUntilMs,
                        timingSource = line,
                    ),
                )
            } else {
                line
            }
        }
    }

    private fun isCreditLine(text: String): Boolean {
        val t = text.trim()
        return t == "//" ||
            t.startsWith("作词") && (':' in t || '：' in t) && t.length < 40 ||
            t.startsWith("作曲") && (':' in t || '：' in t) && t.length < 40 ||
            t.startsWith("编曲") && (':' in t || '：' in t) && t.length < 40
    }

    private fun toMillis(min: String, sec: String, frac: String): Long {
        val m = min.toLongOrNull() ?: 0L
        val s = sec.toLongOrNull() ?: 0L
        val f = when (frac.length) {
            0 -> 0L
            1 -> (frac.toLongOrNull() ?: 0L) * 100L
            2 -> (frac.toLongOrNull() ?: 0L) * 10L
            else -> frac.take(3).toLongOrNull() ?: 0L
        }
        return m * 60_000L + s * 1_000L + f
    }

    private fun hmsToMillis(h: String, m: String, s: String, ms: String): Long {
        val hours = h.toLongOrNull() ?: 0L
        val minutes = m.toLongOrNull() ?: 0L
        val seconds = s.toLongOrNull() ?: 0L
        val millis = ms.padEnd(3, '0').take(3).toLongOrNull() ?: 0L
        return hours * 3_600_000L + minutes * 60_000L + seconds * 1_000L + millis
    }
}

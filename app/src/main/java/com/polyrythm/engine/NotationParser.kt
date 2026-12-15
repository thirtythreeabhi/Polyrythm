package com.polyrythm.engine

/**
 * Euclidean notation import / copy-as-text parser & formatter (§6).
 *
 * Accepts:
 * - E(k,n) or E(k,n,r) terms, separated by commas, '+' or newlines (up to 6 rings)
 * - Literal step strings ('x..x..x.' or '1001001010') -> MANUAL rings
 * - Optional voice prefixes ('kick: E(4,16)')
 */
object NotationParser {

    data class ParseError(val termIndex: Int, val rawTerm: String, val message: String)

    sealed class ParseResult {
        data class Success(val rings: List<RingState>) : ParseResult()
        data class Failure(val errors: List<ParseError>) : ParseResult()
    }

    private val euclidRegex = Regex("""^[Ee]\(\s*(\d+)\s*,\s*(\d+)(?:\s*,\s*(-?\d+))?\s*\)$""")
    private val literalRegex = Regex("""^[xX.01]{1,32}$""")

    fun parse(input: String, existingRings: List<RingState> = emptyList()): ParseResult {
        val rawTerms = splitTopLevelTerms(input)
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        if (rawTerms.isEmpty()) {
            return ParseResult.Failure(listOf(ParseError(0, "", "Input is empty")))
        }
        if (rawTerms.size > 6) {
            return ParseResult.Failure(
                listOf(ParseError(6, rawTerms[6], "Maximum 6 rings supported (found ${rawTerms.size})"))
            )
        }

        val parsedRings = ArrayList<RingState>(rawTerms.size)
        val errors = ArrayList<ParseError>()

        rawTerms.forEachIndexed { idx, raw ->
            val base = existingRings.getOrNull(idx) ?: RingState(id = idx)
            var voiceOverride: VoiceType? = null
            var expr = raw

            val colonIdx = raw.indexOf(':')
            if (colonIdx >= 0) {
                val voiceToken = raw.substring(0, colonIdx).trim()
                expr = raw.substring(colonIdx + 1).trim()
                voiceOverride = parseVoice(voiceToken)
                if (voiceOverride == null) {
                    errors.add(ParseError(idx, raw, "Unknown voice '$voiceToken'"))
                    return@forEachIndexed
                }
            }

            val euclidMatch = euclidRegex.matchEntire(expr)
            if (euclidMatch != null) {
                val k = euclidMatch.groupValues[1].toIntOrNull()
                val n = euclidMatch.groupValues[2].toIntOrNull()
                val r = euclidMatch.groupValues[3].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0

                if (n == null || n !in 1..32) {
                    errors.add(ParseError(idx, raw, "Steps N must be 1..32"))
                    return@forEachIndexed
                }
                if (k == null || k !in 0..n) {
                    errors.add(ParseError(idx, raw, "Pulses K must be 0..$n"))
                    return@forEachIndexed
                }
                val normR = ((r % n) + n) % n
                parsedRings.add(
                    base.copy(
                        id = idx,
                        steps = n,
                        pulses = k,
                        rotation = normR,
                        patternSource = PatternSource.EUCLIDEAN,
                        voiceType = voiceOverride ?: base.voiceType
                    )
                )
            } else if (literalRegex.matches(expr)) {
                val n = expr.length
                var mask = 0
                var k = 0
                for (j in 0 until n) {
                    val c = expr[j]
                    if (c == 'x' || c == 'X' || c == '1') {
                        mask = mask or (1 shl j)
                        k++
                    }
                }
                parsedRings.add(
                    base.copy(
                        id = idx,
                        steps = n,
                        pulses = k,
                        rotation = 0,
                        patternSource = PatternSource.MANUAL,
                        manualMask = mask,
                        voiceType = voiceOverride ?: base.voiceType
                    )
                )
            } else {
                errors.add(ParseError(idx, raw, "Invalid term '$raw' (expected E(k,n[,r]) or x./10 string)"))
            }
        }

        return if (errors.isEmpty()) ParseResult.Success(parsedRings) else ParseResult.Failure(errors)
    }

    private fun splitTopLevelTerms(input: String): List<String> {
        val result = ArrayList<String>()
        val current = StringBuilder()
        var parenDepth = 0
        for (ch in input) {
            when (ch) {
                '(' -> {
                    parenDepth++
                    current.append(ch)
                }
                ')' -> {
                    if (parenDepth > 0) parenDepth--
                    current.append(ch)
                }
                '+', '\n', '\r' -> {
                    result.add(current.toString())
                    current.setLength(0)
                }
                ',' -> {
                    if (parenDepth == 0) {
                        result.add(current.toString())
                        current.setLength(0)
                    } else {
                        current.append(ch)
                    }
                }
                else -> current.append(ch)
            }
        }
        if (current.isNotEmpty()) result.add(current.toString())
        return result
    }

    private fun parseVoice(token: String): VoiceType? {
        val norm = token.uppercase().replace(' ', '_').replace('-', '_')
        return VoiceType.entries.firstOrNull {
            it.name == norm || it.displayName.uppercase().replace(' ', '_') == norm
        }
    }

    fun formatCompactSummary(scene: SceneState, ringCount: Int): String {
        return scene.rings.take(ringCount).joinToString(" · ") { ring ->
            when (ring.patternSource) {
                PatternSource.MANUAL -> {
                    val pat = Bjorklund.patternForRing(ring)
                    pat.joinToString("") { if (it) "x" else "." }
                }
                else -> "E(${ring.pulses},${ring.steps})"
            }
        }
    }

    fun formatFullText(scene: SceneState, ringCount: Int): String {
        return scene.rings.take(ringCount).joinToString("\n") { ring ->
            val voice = ring.voiceType.name.lowercase()
            val body = when (ring.patternSource) {
                PatternSource.MANUAL -> {
                    val pat = Bjorklund.patternForRing(ring)
                    pat.joinToString("") { if (it) "x" else "." }
                }
                else -> if (ring.rotation == 0) {
                    "E(${ring.pulses},${ring.steps})"
                } else {
                    "E(${ring.pulses},${ring.steps},${ring.rotation})"
                }
            }
            "$voice: $body"
        }
    }
}

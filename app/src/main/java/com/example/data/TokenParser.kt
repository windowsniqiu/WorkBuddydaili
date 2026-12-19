package com.example.data

import com.squareup.moshi.JsonAdapter
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import java.security.MessageDigest

data class ParsedToken(
    val label: String,
    val accessToken: String,
    val refreshToken: String? = null,
    val uid: String? = null,
    val enterpriseId: String? = null,
    val domain: String? = null,
    val expiresAtMs: Long? = null,
    val sourceFile: String = "manual"
)

data class TokenParseResult(
    val tokens: List<ParsedToken>,
    val skippedLines: Int = 0,
    val duplicateInBatch: Int = 0,
    val formatDetected: String = "text"
)

data class TokenImportSummary(
    val addedCount: Int,
    val updatedCount: Int,
    val skippedCount: Int,
    val duplicateCount: Int,
    val formatDetected: String
)

object TokenParser {
    private val moshi = Moshi.Builder().build()
    private val anyAdapter: JsonAdapter<Any> = moshi.adapter(Any::class.java)
    private val mapType = Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
    private val mapAdapter: JsonAdapter<Map<String, Any?>> = moshi.adapter(mapType)

    private val ACCESS_TOKEN_KEYS = listOf(
        "accessToken", "access_token", "token", "id_token", "apiKey", "api_key"
    )
    private val REFRESH_TOKEN_KEYS = listOf("refreshToken", "refresh_token")
    private val UID_KEYS = listOf("uid", "userId", "user_id", "sub", "id")
    private val LABEL_KEYS = listOf("nickname", "name", "username", "label", "email", "remark")
    private val ENTERPRISE_KEYS = listOf("enterpriseId", "enterprise_id", "orgId", "tenantId")
    private val DOMAIN_KEYS = listOf("domain", "endpoint", "baseUrl", "host")
    private val EXP_KEYS = listOf("expiresAt", "expires_at", "expireAt", "expire_at", "exp", "expiresIn", "expires_in")

    private val ENV_LINE_REGEX = Regex(
        """^(?:export\s+)?(?:WORKBUDDY_)?(?:CODEBUDDY_)?(?:ACCESS_)?TOKEN\s*[:=]\s*["']?([^"'\s]+)["']?$""",
        RegexOption.IGNORE_CASE
    )
    private val HEADER_BEARER_REGEX = Regex("""^Bearer\s+(\S+)$""", RegexOption.IGNORE_CASE)
    private val INLINE_JSON_REGEX = Regex("""^\{.*\}$""")

    fun parse(rawContent: String, sourceFileName: String = "manual"): TokenParseResult {
        val cleaned = rawContent.removePrefix("\uFEFF").trim()
        if (cleaned.isEmpty()) {
            return TokenParseResult(emptyList(), 0, 0, "empty")
        }

        val candidates = mutableListOf<ParsedToken>()
        var skipped = 0
        val format: String

        if (cleaned.startsWith("{") || cleaned.startsWith("[")) {
            val parsedJson = tryParseJson(cleaned, sourceFileName)
            if (parsedJson != null) {
                candidates.addAll(parsedJson)
                format = if (cleaned.startsWith("[")) "json_array" else "json_object"
            } else {
                val linesResult = parseLines(cleaned, sourceFileName)
                candidates.addAll(linesResult.first)
                skipped = linesResult.second
                format = "text_lines"
            }
        } else {
            val linesResult = parseLines(cleaned, sourceFileName)
            candidates.addAll(linesResult.first)
            skipped = linesResult.second
            format = "text_lines"
        }

        // Deduplicate within the same batch by SHA-256 fingerprint, keeping richest metadata
        val deduped = LinkedHashMap<String, ParsedToken>()
        var dupCount = 0
        for (item in candidates) {
            val normalizedToken = item.accessToken.trim()
            if (!isPlausibleToken(normalizedToken)) {
                skipped++
                continue
            }
            val enriched = enrichFromJwt(item.copy(accessToken = normalizedToken), sourceFileName)
            val hash = sha256(normalizedToken)
            val existing = deduped[hash]
            if (existing == null) {
                deduped[hash] = enriched
            } else {
                dupCount++
                deduped[hash] = existing.copy(
                    label = if (existing.label.isBlank() || existing.label.startsWith("Token ")) enriched.label else existing.label,
                    refreshToken = existing.refreshToken ?: enriched.refreshToken,
                    uid = existing.uid ?: enriched.uid,
                    enterpriseId = existing.enterpriseId ?: enriched.enterpriseId,
                    domain = existing.domain ?: enriched.domain,
                    expiresAtMs = existing.expiresAtMs ?: enriched.expiresAtMs
                )
            }
        }

        return TokenParseResult(
            tokens = deduped.values.toList(),
            skippedLines = skipped,
            duplicateInBatch = dupCount,
            formatDetected = format
        )
    }

    private fun tryParseJson(text: String, sourceFileName: String): List<ParsedToken>? {
        return try {
            val root = anyAdapter.fromJson(text) ?: return null
            val out = mutableListOf<ParsedToken>()
            extractFromJsonValue(root, sourceFileName, out, depth = 0)
            out
        } catch (_: Exception) {
            null
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun extractFromJsonValue(
        value: Any?,
        sourceFileName: String,
        out: MutableList<ParsedToken>,
        depth: Int
    ) {
        if (depth > 6 || value == null) return
        when (value) {
            is String -> {
                val token = stripBearer(value.trim())
                if (isPlausibleToken(token)) {
                    out.add(ParsedToken(label = deriveDefaultLabel(sourceFileName, out.size + 1), accessToken = token, sourceFile = sourceFileName))
                }
            }
            is List<*> -> {
                for (entry in value) {
                    extractFromJsonValue(entry, sourceFileName, out, depth + 1)
                }
            }
            is Map<*, *> -> {
                val map = value as Map<String, Any?>
                val directToken = findFirstString(map, ACCESS_TOKEN_KEYS)?.let { stripBearer(it) }
                if (directToken != null && isPlausibleToken(directToken)) {
                    val accountMap = (map["account"] as? Map<String, Any?>)
                        ?: (map["user"] as? Map<String, Any?>)
                        ?: (map["profile"] as? Map<String, Any?>)
                    val uid = findFirstString(map, UID_KEYS)
                        ?: accountMap?.let { findFirstString(it, UID_KEYS) }
                    val labelRaw = findFirstString(map, LABEL_KEYS)
                        ?: accountMap?.let { findFirstString(it, LABEL_KEYS) }
                        ?: uid
                        ?: deriveDefaultLabel(sourceFileName, out.size + 1)
                    val refresh = findFirstString(map, REFRESH_TOKEN_KEYS)
                    val enterpriseId = findFirstString(map, ENTERPRISE_KEYS)
                        ?: accountMap?.let { findFirstString(it, ENTERPRISE_KEYS) }
                    val domain = findFirstString(map, DOMAIN_KEYS)
                        ?: accountMap?.let { findFirstString(it, DOMAIN_KEYS) }
                    val expiresAtMs = extractExpiresAtMs(map)
                        ?: accountMap?.let { extractExpiresAtMs(it) }
                    out.add(
                        ParsedToken(
                            label = labelRaw.take(64),
                            accessToken = directToken,
                            refreshToken = refresh,
                            uid = uid?.take(64),
                            enterpriseId = enterpriseId?.take(64),
                            domain = domain?.take(128),
                            expiresAtMs = expiresAtMs,
                            sourceFile = sourceFileName
                        )
                    )
                } else {
                    // Traverse nested containers like {"auth": {...}, "data": [...], "tokens": [...]}
                    for ((k, v) in map) {
                        val lower = k.lowercase()
                        if (lower in setOf("auth", "data", "tokens", "accounts", "items", "list", "credentials", "session", "sessions", "result", "records")) {
                            extractFromJsonValue(v, sourceFileName, out, depth + 1)
                        } else if (v is Map<*, *> || v is List<*>) {
                            extractFromJsonValue(v, sourceFileName, out, depth + 1)
                        }
                    }
                }
            }
        }
    }

    private fun parseLines(text: String, sourceFileName: String): Pair<List<ParsedToken>, Int> {
        val out = mutableListOf<ParsedToken>()
        var skipped = 0
        val lines = text.lineSequence()
        var index = 0
        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("//") || line.startsWith(";")) {
                continue
            }
            index++

            // Inline JSON object on a single line (NDJSON)
            if (INLINE_JSON_REGEX.matches(line)) {
                val parsed = tryParseJson(line, sourceFileName)
                if (!parsed.isNullOrEmpty()) {
                    out.addAll(parsed)
                    continue
                }
            }

            // .env style ACCESS_TOKEN=...
            val envMatch = ENV_LINE_REGEX.matchEntire(line)
            if (envMatch != null) {
                val tok = stripBearer(envMatch.groupValues[1])
                if (isPlausibleToken(tok)) {
                    out.add(ParsedToken(label = deriveDefaultLabel(sourceFileName, out.size + 1), accessToken = tok, sourceFile = sourceFileName))
                    continue
                }
            }

            // Authorization: Bearer xxx or Bearer xxx
            val bearerValue = if (line.startsWith("authorization:", ignoreCase = true)) {
                line.substringAfter(":").trim()
            } else {
                line
            }
            val bearerMatch = HEADER_BEARER_REGEX.matchEntire(bearerValue)
            if (bearerMatch != null) {
                val tok = bearerMatch.groupValues[1].trim()
                if (isPlausibleToken(tok)) {
                    out.add(ParsedToken(label = deriveDefaultLabel(sourceFileName, out.size + 1), accessToken = tok, sourceFile = sourceFileName))
                    continue
                }
            }

            // Delimited formats: label|token, label,token, label:token (avoid splitting URLs or header lines)
            val delimited = parseDelimitedLine(line)
            if (delimited != null) {
                val (labelPart, tokenPart) = delimited
                val cleanedToken = stripBearer(tokenPart.trim().trim('"', '\''))
                if (isPlausibleToken(cleanedToken)) {
                    val safeLabel = labelPart.trim().trim('"', '\'').take(64)
                        .ifBlank { deriveDefaultLabel(sourceFileName, out.size + 1) }
                    out.add(ParsedToken(label = safeLabel, accessToken = cleanedToken, sourceFile = sourceFileName))
                    continue
                }
            }

            // Plain raw token per line (ignore CSV headers like "label,access_token")
            val stripped = stripBearer(line.trim('"', '\''))
            if (isPlausibleToken(stripped) && !stripped.contains(' ') && !stripped.equals("access_token", ignoreCase = true)) {
                out.add(
                    ParsedToken(
                        label = deriveDefaultLabel(sourceFileName, out.size + 1),
                        accessToken = stripped,
                        sourceFile = sourceFileName
                    )
                )
            } else {
                skipped++
            }
        }
        return out to skipped
    }

    private fun parseDelimitedLine(line: String): Pair<String, String>? {
        val delimiters = charArrayOf('|', '\t', ',')
        for (d in delimiters) {
            val idx = line.indexOf(d)
            if (idx > 0 && idx < line.length - 1) {
                val left = line.substring(0, idx)
                val right = line.substring(idx + 1)
                if (isPlausibleToken(right.trim().trim('"', '\''))) {
                    return left to right
                }
                if (isPlausibleToken(left.trim().trim('"', '\''))) {
                    return right to left
                }
            }
        }
        // Colon separator only if right side looks like a token (long enough, no spaces)
        val colonIdx = line.indexOf(':')
        if (colonIdx > 0 && colonIdx < line.length - 1 && !line.startsWith("http", ignoreCase = true)) {
            val left = line.substring(0, colonIdx)
            val right = line.substring(colonIdx + 1)
            if (isPlausibleToken(right.trim().trim('"', '\''))) {
                return left to right
            }
        }
        return null
    }

    private fun enrichFromJwt(token: ParsedToken, sourceFileName: String): ParsedToken {
        val parts = token.accessToken.split('.')
        if (parts.size != 3) return token
        val payloadJson = try {
            decodeBase64Url(parts[1])
        } catch (_: Exception) {
            return token
        }
        val map = try {
            mapAdapter.fromJson(payloadJson)
        } catch (_: Exception) {
            null
        } ?: return token

        val expMs = token.expiresAtMs ?: extractExpiresAtMs(map)
        val uid = token.uid ?: findFirstString(map, UID_KEYS)
        val label = if (token.label.isBlank() || token.label.startsWith("Token ") || token.label == sourceFileName) {
            findFirstString(map, LABEL_KEYS) ?: uid ?: token.label
        } else {
            token.label
        }
        val enterpriseId = token.enterpriseId ?: findFirstString(map, ENTERPRISE_KEYS)
        return token.copy(
            label = label.take(64),
            uid = uid?.take(64),
            enterpriseId = enterpriseId?.take(64),
            expiresAtMs = expMs
        )
    }

    private fun extractExpiresAtMs(map: Map<String, Any?>): Long? {
        for (key in EXP_KEYS) {
            val raw = map[key] ?: continue
            val numeric = when (raw) {
                is Number -> raw.toLong()
                is String -> raw.toLongOrNull() ?: parseIsoTimestampMs(raw)
                else -> null
            } ?: continue
            return when {
                key.equals("expiresIn", true) || key.equals("expires_in", true) ->
                    System.currentTimeMillis() + numeric * 1000L
                numeric in 1_000_000_000L..9_999_999_999L -> numeric * 1000L // epoch seconds
                numeric > 1_000_000_000_000L -> numeric // epoch milliseconds
                else -> null
            }
        }
        return null
    }

    private fun parseIsoTimestampMs(raw: String): Long? {
        return try {
            val cleaned = raw.trim()
            if (cleaned.length >= 19 && cleaned[4] == '-' && cleaned[10] == 'T') {
                java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US).apply {
                    timeZone = java.util.TimeZone.getTimeZone("UTC")
                }.parse(cleaned.substring(0, 19))?.time
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun findFirstString(map: Map<String, Any?>, keys: List<String>): String? {
        for (key in keys) {
            val v = map[key]
            if (v is String && v.isNotBlank()) return v.trim()
            if (v is Number) return v.toLong().toString()
        }
        return null
    }

    private fun stripBearer(raw: String): String {
        return if (raw.startsWith("Bearer ", ignoreCase = true)) {
            raw.substring(7).trim()
        } else {
            raw.trim()
        }
    }

    private fun deriveDefaultLabel(sourceFileName: String, index: Int): String {
        val base = sourceFileName.substringBeforeLast('.').take(24).trim()
        return if (base.isNotBlank() && base != "manual" && base != "paste") {
            "$base #$index"
        } else {
            "Token #$index"
        }
    }

    fun isPlausibleToken(token: String): Boolean {
        if (token.length < 16 || token.length > 8192) return false
        if (token.any { it.isWhitespace() || it.code < 0x21 || it.code > 0x7E }) return false
        return true
    }

    fun maskToken(token: String): String {
        val trimmed = token.trim()
        if (trimmed.length <= 12) return "••••••••"
        return "${trimmed.take(6)}••••${trimmed.takeLast(4)}"
    }

    fun sha256(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return buildString(digest.size * 2) {
            for (b in digest) {
                val i = b.toInt() and 0xFF
                append("0123456789abcdef"[i ushr 4])
                append("0123456789abcdef"[i and 0x0F])
            }
        }
    }

    /**
     * Pure-Kotlin Base64URL decoder compatible with Android minSdk 24 and JVM unit tests.
     */
    private fun decodeBase64Url(input: String): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        val clean = input.trim().trimEnd('=')
        val out = ByteArray((clean.length * 3) / 4)
        var outIndex = 0
        var buffer = 0
        var bits = 0
        for (c in clean) {
            val valIdx = alphabet.indexOf(c)
            if (valIdx < 0) continue
            buffer = (buffer shl 6) or valIdx
            bits += 6
            if (bits >= 8) {
                bits -= 8
                if (outIndex < out.size) {
                    out[outIndex++] = ((buffer shr bits) and 0xFF).toByte()
                }
            }
        }
        return String(out, 0, outIndex, Charsets.UTF_8)
    }
}

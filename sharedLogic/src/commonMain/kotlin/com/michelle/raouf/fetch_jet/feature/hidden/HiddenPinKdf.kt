package com.michelle.raouf.fetch_jet.feature.hidden

import okio.Buffer
import okio.ByteString.Companion.encodeUtf8

/** RFC 8018 PBKDF2-HMAC-SHA256, one 256-bit block. Native fallback is independently vector-tested. */
internal fun commonPinKdf(secret: String, salt: ByteArray, rounds: Int): ByteArray {
    require(rounds > 0 && salt.isNotEmpty())
    val key = secret.encodeUtf8()
    var u = Buffer().write(salt).writeInt(1).readByteString().hmacSha256(key)
    val output = u.toByteArray()
    repeat(rounds - 1) {
        u = u.hmacSha256(key)
        for (i in output.indices) output[i] = (output[i].toInt() xor u[i].toInt()).toByte()
    }
    return output
}

internal expect fun pinKdf(secret: String, salt: ByteArray, rounds: Int): ByteArray

internal fun constantTimeHashEquals(first: String, second: String): Boolean {
    if (first.length != second.length) return false
    var diff = 0
    for (i in first.indices) diff = diff or (first[i].code xor second[i].code)
    return diff == 0
}

package com.michelle.raouf.fetch_jet.feature.hidden

import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

internal actual fun pinKdf(secret: String, salt: ByteArray, rounds: Int): ByteArray {
    val password = secret.toCharArray()
    val spec = PBEKeySpec(password, salt, rounds, 256)
    return try {
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    } finally {
        password.fill('\u0000')
        spec.clearPassword()
    }
}

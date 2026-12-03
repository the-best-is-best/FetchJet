package com.michelle.raouf.fetch_jet.core.update

import io.ktor.util.decodeBase64Bytes
import java.io.File
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

internal actual fun verifyUpdateSignature(path: String, signatureBase64: String): Boolean {
    val signature = try {
        signatureBase64.trim().decodeBase64Bytes()
    } catch (_: Exception) {
        return false
    }
    return UPDATE_PUBLIC_KEYS.any { key ->
        try {
            val publicKey = KeyFactory.getInstance("EC")
                .generatePublic(X509EncodedKeySpec(key.decodeBase64Bytes()))
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(publicKey)
            File(path).inputStream().buffered().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    verifier.update(buffer, 0, n)
                }
            }
            verifier.verify(signature)
        } catch (_: Exception) {
            false
        }
    }
}

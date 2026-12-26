@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.michelle.raouf.fetch_jet.feature.hidden

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import platform.CoreCrypto.CCKeyDerivationPBKDF
import platform.CoreCrypto.kCCPBKDF2
import platform.CoreCrypto.kCCPRFHmacAlgSHA256
import platform.CoreCrypto.kCCSuccess

internal actual fun pinKdf(secret: String, salt: ByteArray, rounds: Int): ByteArray {
    require(rounds > 0 && secret.isNotEmpty() && salt.isNotEmpty())
    val password = secret.encodeToByteArray()
    val key = ByteArray(32)
    try {
        val status = password.usePinned { pass ->
            salt.usePinned { bytes ->
                key.usePinned { output ->
                    CCKeyDerivationPBKDF(kCCPBKDF2.toUInt(), pass.addressOf(0), password.size.convert(),
                        bytes.addressOf(0).reinterpret(), salt.size.convert(), kCCPRFHmacAlgSHA256.toUInt(),
                        rounds.toUInt(), output.addressOf(0).reinterpret(), key.size.convert())
                }
            }
        }
        check(status == kCCSuccess) { "PBKDF2 failed" }
        return key
    } catch (e: Exception) {
        key.fill(0)
        throw e
    } finally {
        password.fill(0)
    }
}

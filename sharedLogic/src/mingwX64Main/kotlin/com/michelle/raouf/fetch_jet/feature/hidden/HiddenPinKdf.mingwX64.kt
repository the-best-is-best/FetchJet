@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.michelle.raouf.fetch_jet.feature.hidden

import kotlinx.cinterop.*
import platform.windows.BCryptOpenAlgorithmProvider
import platform.windows.BCryptCloseAlgorithmProvider
import platform.windows.BCryptDeriveKeyPBKDF2
import platform.windows.BCRYPT_ALG_HANDLE_HMAC_FLAG

internal actual fun pinKdf(secret: String, salt: ByteArray, rounds: Int): ByteArray = memScoped {
    require(rounds > 0 && secret.isNotEmpty() && salt.isNotEmpty())
    val password = secret.encodeToByteArray()
    val key = ByteArray(32)
    val handle = alloc<COpaquePointerVar>()
    try {
        check(BCryptOpenAlgorithmProvider(handle.ptr, "SHA256", null, BCRYPT_ALG_HANDLE_HMAC_FLAG.toUInt()) == 0)
        val provider = checkNotNull(handle.value)
        try {
            val status = password.usePinned { pass ->
                salt.usePinned { bytes ->
                    key.usePinned { output ->
                        BCryptDeriveKeyPBKDF2(provider, pass.addressOf(0).reinterpret(), password.size.toUInt(),
                            bytes.addressOf(0).reinterpret(), salt.size.toUInt(), rounds.toULong(),
                            output.addressOf(0).reinterpret(), key.size.toUInt(), 0u)
                    }
                }
            }
            check(status == 0) { "PBKDF2 failed" }
            key
        } finally {
            BCryptCloseAlgorithmProvider(provider, 0u)
        }
    } catch (e: Exception) {
        key.fill(0)
        throw e
    } finally {
        password.fill(0)
    }
}

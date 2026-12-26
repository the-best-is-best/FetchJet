package com.michelle.raouf.fetch_jet.feature.hidden

import com.michelle.raouf.fetch_jet.platform.linux.LinuxCrypto

internal actual fun pinKdf(secret: String, salt: ByteArray, rounds: Int): ByteArray =
    if (LinuxCrypto.isAvailable) LinuxCrypto.pbkdf2Sha256(secret, salt, rounds)
    else commonPinKdf(secret, salt, rounds)

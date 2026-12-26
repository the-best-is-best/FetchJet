package com.michelle.raouf.fetch_jet.feature.archive_extract

import okio.Source

actual object ExternalArchiver {
    actual fun available(): Boolean = false

    actual suspend fun streamEntry(archive: String, entry: ExternalEntry, password: String?, consume: suspend (Source) -> Unit) {
        throw ArchiveException("this kind of archive needs 7-Zip, which this device cannot run")
    }
}

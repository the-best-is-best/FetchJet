package com.michelle.raouf.fetch_jet.feature.archive_extract

import okio.Source

class ArchivePasswordException(val wrong: Boolean) :
    ArchiveException(if (wrong) "the password is wrong" else "this archive has a password")

expect object ExternalArchiver {
    fun available(): Boolean

    suspend fun streamEntry(archive: String, entry: ExternalEntry, password: String?, consume: suspend (Source) -> Unit)
}

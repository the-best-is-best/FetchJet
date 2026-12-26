package com.michelle.raouf.fetch_jet.feature.archive_extract

import okio.Source

class ExternalEntry(
    val path: String,
    val size: Long,
    val isDirectory: Boolean,
    val isLink: Boolean,
    val crc: Long? = null,
    val executable: Boolean = false,
)

/** The entries 7-Zip reports for [archive], read before anything is written to disk. */
internal expect suspend fun listWithExternalArchiver(archive: String, password: String?): List<ExternalEntry>

/** Only the app owns output paths. The external tool supplies one file's bytes. */
internal class ExternalArchiveAccess(
    val available: () -> Boolean,
    val list: suspend (String, String?) -> List<ExternalEntry>,
    val stream: suspend (String, ExternalEntry, String?, suspend (Source) -> Unit) -> Unit,
)

internal val platformExternalArchiveAccess = ExternalArchiveAccess(
    available = { ExternalArchiver.available() },
    list = { archive, password -> listWithExternalArchiver(archive, password) },
    stream = { archive, entry, password, consume ->
        ExternalArchiver.streamEntry(archive, entry, password, consume)
    },
)

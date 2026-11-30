package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.domain.model.MediaQualityEntry

/**
 * The quality the browser asked for. Every quality of an HLS playlist has the same format id, so
 * the extension also names the quality's own playlist ([variantUrl]). Its signature may differ
 * between two reads of the master: the address without its query then decides, but only when one
 * quality has it. Null = not there: never another quality instead of the one picked.
 */
fun askedQuality(list: List<MediaQualityEntry>, formatId: String, variantUrl: String = ""): MediaQualityEntry? {
    val ofFormat = list.filter { it.formatId == formatId }
    if (variantUrl.isBlank()) return ofFormat.firstOrNull()
    return ofFormat.firstOrNull { it.directUrl == variantUrl }
        ?: ofFormat.singleOrNull { it.directUrl.substringBefore('?') == variantUrl.substringBefore('?') }
}

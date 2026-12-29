package com.michelle.raouf.fetch_jet.nativeapp.dto

import kotlinx.serialization.Serializable

enum class EngineCode { HTTP_DIRECT, BITTORRENT, MEDIA_STREAM }

enum class AddModeCode { SINGLE, LINK_LIST, PLAYLIST }

@Serializable
data class EngineChoiceDto(
    val engine: Int = 0,
    val icon: String = "",
    val label: String = "",
    val selected: Boolean = false,
)

@Serializable
data class ModelRowDto(
    val key: String = "",
    val group: String = "",
    val label: String = "",
    val size: String = "",
    val selected: Boolean = false,
    val available: Boolean = false,
)

@Serializable
data class ChoiceDto(
    val value: Int = 0,
    val label: String = "",
    val selected: Boolean = false,
)

@Serializable
data class GrabGroupDto(
    val folder: String = "",
    val label: String = "",
    val selected: Boolean = false,
)

@Serializable
data class QuickFolderDto(
    val icon: String = "",
    val label: String = "",
    val path: String = "",
)

@Serializable
data class AddDto(
    val visible: Boolean = false,
    val url: String = "",
    val urlRev: Int = 0,
    val canImportTxt: Boolean = false,
    val canOpenTorrent: Boolean = false,
    val mode: Int = 0,
    val engine: Int = 0,
    val engines: List<EngineChoiceDto> = emptyList(),
    val scheduleNow: Boolean = false,
    val scheduleAtTime: Boolean = false,
    val scheduleHour: String = "",
    val scheduleMinute: String = "",
    val scheduleRev: Int = 0,
    val schedulePm: Boolean = false,
    val scheduleDays: List<ChoiceDto> = emptyList(),
    val scheduleError: String = "",
    val scheduleStartsAt: String = "",
    val connectionsShown: Boolean = false,
    val connections: List<ChoiceDto> = emptyList(),
    val fileNameShown: Boolean = false,
    val fileName: String = "",
    val fileNameRev: Int = 0,
    val fileNameBusy: Boolean = false,
    val fileNameCanReset: Boolean = false,
    val fileNameNeeded: Boolean = false,
    val fileNameHasExtension: Boolean = false,
    val checksumShown: Boolean = false,
    val checksum: String = "",
    val checksumRev: Int = 0,
    val modelScope: String = "",
    val modelRepo: String = "",
    val modelRevision: String = "",
    val modelTitle: String = "",
    val modelSummary: String = "",
    val modelReview: Boolean = false,
    val modelAction: String = "",
    val modelEdit: String = "",
    val modelRows: List<ModelRowDto> = emptyList(),
    val testLinkShown: Boolean = false,
    val testLinkBusy: Boolean = false,
    val testLinkOk: Boolean = false,
    val testLinkText: String = "",
    val signInSite: String = "",
    val signInOpen: Boolean = false,
    val signInCanSave: Boolean = false,
    val signInRev: Int = 0,
    val destination: String = "",
    val destinationRev: Int = 0,
    val folderRule: String = "",
    val quickFolders: List<QuickFolderDto> = emptyList(),
    val linkSummary: String = "",
    val linkBefore: String = "",
    val linkAllSelected: Boolean = false,
    val linkPickable: Boolean = false,
    val linkFolder: String = "",
    val linkFolderRev: Int = 0,
    val grabShown: Boolean = false,
    val grabDepthHidden: Boolean = false,
    val engineHidden: Boolean = false,
    val checkingLink: Boolean = false,
    val grabRunning: Boolean = false,
    val grabReading: String = "",
    val grabDepths: List<ChoiceDto> = emptyList(),
    val grabNote: String = "",
    val grabGroups: List<GrabGroupDto> = emptyList(),
    val linkGrabbed: Boolean = false,
    val leechShown: Boolean = false,
    val leech: Boolean = false,
    val error: String = "",
    val showRetry: Boolean = false,
    val primaryLabel: String = "",
    val primaryEnabled: Boolean = false,
    val loading: Boolean = false,
)

package com.michelle.raouf.fetch_jet.domain.model

import com.michelle.raouf.fetch_jet.core.i18n.data_provider.AppLocalization
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.EnglishProvider
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.michelle.raouf.fetch_jet.feature.http_downloader.canReplaceHttpLink
import com.michelle.raouf.fetch_jet.core.i18n.start.appLanguages
import com.michelle.raouf.fetch_jet.feature.file_scan.ANTIVIRUS_BLOCKED_ERROR
import com.michelle.raouf.fetch_jet.feature.torrent_engine.TORRENT_ESCAPES_FOLDER_ERROR
import com.tbib.kmp_localization.LocalizationManager

enum class DownloadErrorCategory {
    SIGN_IN_REQUIRED,
    ACCESS_DENIED,
    EXPIRED_LINK,
    NOT_AVAILABLE,
    TEMPORARY_FAILURE,
    UNKNOWN,
    STORAGE,
    SOURCE_CHANGED,
    VERIFICATION,
    TORRENT,
    CLIP,
}

enum class DownloadErrorAction {
    RETRY,
    REFRESH_LINK,
    OPEN_CREDENTIALS,
    OPEN_IN_BROWSER,
    NONE,
}

private fun errorStrings(): AppLocalization =
    runCatching { LocalizationManager.Strings }.getOrDefault(EnglishProvider)

data class DownloadErrorInfo(
    val category: DownloadErrorCategory,
    val summary: String,
    val action: DownloadErrorAction,
    val actionLabel: String?,
    val helpTitle: String,
    val helpSteps: List<String>,
    val technicalDetails: String,
) {
    val listSummary: String
        get() = when (action) {
            DownloadErrorAction.RETRY -> "$summary ${errorStrings().errorHintTryAgain}"
            DownloadErrorAction.REFRESH_LINK -> "$summary ${errorStrings().errorHintRefreshLink}"
            DownloadErrorAction.OPEN_CREDENTIALS -> "$summary ${errorStrings().errorHintCredentials}"
            DownloadErrorAction.OPEN_IN_BROWSER -> if (category == DownloadErrorCategory.ACCESS_DENIED) {
                summary
            } else {
                "$summary ${errorStrings().errorHintCheckBrowser}"
            }
            DownloadErrorAction.NONE -> summary
        }
}

object DownloadErrorClassifier {
    /**
     * True when a media-inspection failure (yt-dlp's last "ERROR:" line) means the site wants
     * the user signed in. yt-dlp words this differently per site, so it is broader than [classify].
     */
    /** yt-dlp's "ERROR:" line without its bug-report boilerplate and internal "[Site] id:" tag. */
    fun plainMediaReason(raw: String): String {
        val text = raw
            .removePrefix("ERROR:").trim()
            .replace(Regex(""";?\s*please report this issue.*$""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), "")
            .trim()
        // "[Site] id: message" or "[Site] message": drop the tag, and the id after it when there is one.
        val tag = Regex("""^\[[^\]]+]\s*""").find(text)
        val untagged = if (tag == null) text else text.removePrefix(tag.value).replace(Regex("""^[\w.-]{5,}:\s+"""), "")
        return untagged.trim().trimEnd('!', ';', '.')
    }

    fun mediaNeedsSignIn(reason: String?): Boolean {
        val lower = reason?.lowercase().orEmpty()
        if (lower.isBlank()) return false
        return listOf(
            "login required", "log in", "logged-in", "logged in", "sign in", "sign-in",
            "--cookies", "cookies-from-browser", "use cookies", "authentication required",
            "private video", "this video is private", "members-only", "members only",
            "empty media response", "rate-limit reached or login", "confirm your age", "age-restricted",
        ).any { it in lower } || containsHttpCode(lower, 401)
    }

    private val urlInError = Regex("""(?i)\b(?:https?|ftps?)://\S+|magnet:\?\S+""")
    private val httpStatus = Regex("""\b(?:http(?:/\d+(?:\.\d+)?)?(?:\s+error)?|status(?:\s+code)?)\s*[:=]?\s*([45]\d\d)\b""")
    private val capacity = Regex("""(Download cache|Destination(?: copy)?|HLS merge|HLS join|Media merge|WebM) \([^\r\n]*\) needs (\d+) more bytes, (\d+) available""")

    private fun size(bytes: Long): String {
        val units = listOf("B", "KB", "MB", "GB", "TB", "PB", "EB")
        var value = bytes.toDouble()
        var index = 0
        while (value >= 1024 && index < units.lastIndex) {
            value /= 1024
            index++
        }
        val amount = ((value * 10).toLong() / 10.0).toString().removeSuffix(".0")
        return "\u2066$amount " + units[index] + "\u2069"
    }

    fun canResumeFromRow(task: DownloadTask): Boolean {
        if (task.retainedSection != null || task.retainedSectionIdentity.isNotEmpty()) return false
        return when (task.status) {
            DownloadStatus.IDLE, DownloadStatus.PAUSED -> true
            DownloadStatus.ERROR -> task.canResume() == true && classify(task)?.action == DownloadErrorAction.RETRY
            else -> false
        }
    }

    internal fun inspectionMessage(reason: String?, fallback: String): String {
        val info = classify(reason, supportsCredentials = false)
        return if (info.category == DownloadErrorCategory.UNKNOWN) fallback else info.summary
    }

    fun classify(task: DownloadTask): DownloadErrorInfo? {
        if (task.status != DownloadStatus.ERROR) return null
        val isHttp = task.url.startsWith("http://", true) || task.url.startsWith("https://", true)
        val info = describe(task.errorMessage, isHttp, !task.hidden && task.canReplaceHttpLink(),
            isHttp && task.engineType == EngineType.HTTP_DIRECT, task)
        if (info.action != DownloadErrorAction.RETRY || task.downloadedBytes <= 0L || task.canResume() != false) return info
        return info.copy(summary = info.summary + " " + errorStrings().errorStartOver)
    }

    fun classify(
        errorMessage: String?,
        url: String? = null,
        canRefreshLink: Boolean = false,
        supportsCredentials: Boolean = true,
    ): DownloadErrorInfo = describe(errorMessage,
        url?.startsWith("http://", true) == true || url?.startsWith("https://", true) == true,
        canRefreshLink, supportsCredentials, null)

    private fun describe(
        errorMessage: String?, isHttpUrl: Boolean, canRefreshLink: Boolean,
        supportsCredentials: Boolean, task: DownloadTask?
    ): DownloadErrorInfo {
        val s = errorStrings()
        val raw = errorMessage?.trim().orEmpty().take(8192)
        val lower = urlInError.replace(raw, "").lowercase()
        val status = httpStatus.find(lower)?.groupValues?.get(1)?.toIntOrNull()
        val diagnostic = status?.let { "HTTP $it" }
        fun containsAny(vararg words: String) = words.any { it in lower }
        fun localized(message: (AppLocalization) -> String) = appLanguages.any { raw.contains(message(it)) }
        fun local(category: DownloadErrorCategory, summary: String, step: String, retry: Boolean = false) =
            DownloadErrorInfo(category, summary,
                if (retry) DownloadErrorAction.RETRY else DownloadErrorAction.NONE,
                if (retry) s.retry else null, s.errorUnknownTitle, listOf(step), diagnostic ?: category.name)

        val missing = containsAny("no such file", "filenotfoundexception", "file not found", "cannot find the file", "enoent")
        val isClip = task != null && task.engineType == EngineType.MEDIA_STREAM && !task.clipByCutting &&
            (!task.clipStart.isNullOrBlank() || !task.clipEnd.isNullOrBlank())
        val retained = isClip && (task?.retainedSection != null || !task?.retainedSectionIdentity.isNullOrEmpty())
        if (ANTIVIRUS_BLOCKED_ERROR in raw || localized { it.scanAntivirusBlockedError }) {
            return local(DownloadErrorCategory.VERIFICATION, s.scanAntivirusBlockedError, s.errorSourceStep)
        }
        if (localized { it.hlsSourceUnverified }) {
            return local(DownloadErrorCategory.SOURCE_CHANGED, s.hlsSourceUnverified, s.errorSourceStep)
        }
        if (task?.checksumVerified == false || (task != null && containsAny("checksum mismatch", "hash mismatch", "sha-256 mismatch"))) {
            return local(DownloadErrorCategory.VERIFICATION, s.checksumMismatch + ". " + s.errorSourceStep, s.errorVerify)
        }
        if (containsAny(
                "verification failed", "failed verification", "signature mismatch", "invalid signature", "integrity check failed",
                "saved download is missing or changed", "interrupted destination copy changed", "unexpected local file size",
                "local file size changed", "incomplete local file", "invalid download map", "invalid content-range"
            )) {
            return local(DownloadErrorCategory.VERIFICATION, s.errorVerify + " " + s.errorSourceStep, s.errorSourceStep)
        }
        if (containsAny("identity changed", "unreadable resource identity", "file changed on the server", "remote file changed", "different file") ||
            localized { it.refreshLinkMismatch }) {
            return local(DownloadErrorCategory.SOURCE_CHANGED, s.refreshLinkMismatch + " " + s.errorSourceStep, s.errorSourceStep)
        }
        if (task?.engineType == EngineType.BITTORRENT) {
            when {
                TORRENT_ESCAPES_FOLDER_ERROR in raw ->
                    return local(DownloadErrorCategory.TORRENT, s.errorTorrentUnsafe, s.errorSourceStep)
                "no files selected" in lower ->
                    return local(DownloadErrorCategory.TORRENT, s.errorTorrentSelect, s.errorTorrentSelect)
                missing || containsAny("bencode", "invalid torrent", ".torrent file is too large") ->
                    return local(DownloadErrorCategory.TORRENT, s.errorTorrentFile, s.errorSourceStep)
            }
        }
        val capacityMatch = capacity.find(raw)
        if (capacityMatch != null || containsAny("enospc", "no space left", "disk full", "not enough space", "disk is full")) {
            val title = when {
                capacityMatch == null -> s.errorLowSpace
                capacityMatch.groupValues[1].startsWith("Destination") -> s.destinationFull
                else -> s.cacheFull
            }
            val need = capacityMatch?.groupValues?.get(2)?.toLongOrNull()
            val free = capacityMatch?.groupValues?.get(3)?.toLongOrNull()
            val sizes = if (need == null || free == null) "" else ". " +
                s.spaceRequired.replace("%1", size(need)).replace("%2", size(free))
            val reason = if (sizes.isEmpty()) title else "$title$sizes."
            return local(DownloadErrorCategory.STORAGE, "$reason " + s.spaceAdvice, s.spaceAdvice, !retained)
        }
        if (containsAny("cannot store a file of", "file too large", "efbig")) {
            return local(DownloadErrorCategory.STORAGE, s.errorSizeLimit, s.errorSizeLimit)
        }
        if (isClip) {
            if (localized { it.clipStartUnavailable }) {
                return local(DownloadErrorCategory.CLIP, s.clipStartUnavailable, s.clipStartUnavailable)
            }
            if (task?.retainedSection == RetainedSectionState.MISSING_START || localized { it.clipMissingStart }) {
                return local(DownloadErrorCategory.CLIP, s.clipMissingStart, s.clipMissingStart)
            }
            if (localized { it.clipContainerMismatch }) {
                return local(DownloadErrorCategory.CLIP, s.clipContainerMismatch + " " + s.errorClipFormat, s.errorClipFormat)
            }
            if (missing || localized { it.clipSavedFileUnavailable }) {
                return local(DownloadErrorCategory.CLIP, s.clipSavedFileUnavailable + " " + s.errorClipCheck, s.errorClipCheck)
            }
            if (localized { it.clipTimingBound }) return local(DownloadErrorCategory.CLIP, s.clipTimingBound, s.clipKeepOriginal)
            if (localized { it.clipLocalTrimHint }) return local(DownloadErrorCategory.CLIP, s.clipLocalTrimHint, s.clipLocalTrim)
            if (retained || localized { it.clipOriginalUnavailable }) {
                return local(DownloadErrorCategory.CLIP, s.clipOriginalUnavailable, s.errorClipCheck)
            }
        }
        if (missing && status == null) return local(DownloadErrorCategory.STORAGE, s.fileMissingTitle + ". " + s.errorStorageAccess, s.errorStorageAccess)
        if (containsAny("permission denied", "accessdeniedexception", "read-only file system", "eacces", "cannot save in this folder") ||
            ("access denied" in lower && status == null && ('\\' in lower || '/' in lower))) {
            return local(DownloadErrorCategory.STORAGE, s.errorStorageAccess, s.errorStorageAccess, !retained)
        }

        // 1. Expired link (410, ExpiredLinkException, or explicit expired/signature messages)
        if (status != 401 && (
            status == 410 ||
            lower.contains("expiredlink") ||
            containsAny("link expired", "url expired", "link has expired", "url has expired", "signature expired", "request has expired", "expired token", "token expired")
        )) {
            val action = if (canRefreshLink) DownloadErrorAction.REFRESH_LINK else DownloadErrorAction.NONE
            val actionLabel = if (canRefreshLink) s.refreshLink else null
            return DownloadErrorInfo(
                category = DownloadErrorCategory.EXPIRED_LINK,
                summary = if (canRefreshLink) s.errorExpiredSummary else s.errorExpiredSummary + " " + s.errorExpiredStepCopy,
                action = action,
                actionLabel = actionLabel,
                helpTitle = s.errorExpiredTitle,
                helpSteps = listOf(
                    if (canRefreshLink) s.errorExpiredStepRefresh
                    else s.errorExpiredStepCopy,
                    s.errorExpiredStepTokens,
                ),
                technicalDetails = diagnostic ?: DownloadErrorCategory.EXPIRED_LINK.name,
            )
        }

        // 2. Sign-in required (401 or explicit auth/login/cookie requirement)
        if (
            status == 401 ||
            lower.contains("unauthorized") ||
            lower.contains("authentication required") ||
            lower.contains("sign in") ||
            lower.contains("login required") ||
            lower.contains("cookies required")
        ) {
            if (!isHttpUrl && !supportsCredentials) {
                return local(DownloadErrorCategory.SIGN_IN_REQUIRED, s.errorSignInSummary, s.errorSourceStep)
            }
            val action = if (supportsCredentials) DownloadErrorAction.OPEN_CREDENTIALS else DownloadErrorAction.OPEN_IN_BROWSER
            val actionLabel = if (supportsCredentials) s.errorCredentialSettings else s.errorOpenInBrowser
            return DownloadErrorInfo(
                category = DownloadErrorCategory.SIGN_IN_REQUIRED,
                summary = s.errorSignInSummary,
                action = action,
                actionLabel = actionLabel,
                helpTitle = s.errorSignInTitle,
                helpSteps = listOf(
                    if (supportsCredentials) s.errorSignInStepCredentials
                    else s.errorSignInStepBrowser,
                    s.errorSignInStepAfter,
                ),
                technicalDetails = diagnostic ?: DownloadErrorCategory.SIGN_IN_REQUIRED.name,
            )
        }

        // 3. Generic HTTP 403 / Access denied (do NOT auto-prompt for credentials)
        if (
            status == 403 ||
            lower.contains("forbidden") ||
            lower.contains("access denied")
        ) {
            val action = if (isHttpUrl) DownloadErrorAction.OPEN_IN_BROWSER else DownloadErrorAction.NONE
            val actionLabel = if (isHttpUrl) s.errorCheckInBrowser else null
            return DownloadErrorInfo(
                category = DownloadErrorCategory.ACCESS_DENIED,
                summary = s.errorDeniedSummary,
                action = action,
                actionLabel = actionLabel,
                helpTitle = s.errorDeniedTitle,
                helpSteps = listOf(
                    s.errorDeniedStepOpen,
                    s.errorDeniedStepCapture,
                ),
                technicalDetails = diagnostic ?: DownloadErrorCategory.ACCESS_DENIED.name,
            )
        }

        // 4. File no longer available (404, 451, not found, removed)
        if (
            status == 404 ||
            status == 451 ||
            (lower.contains("not found") && !containsAny("host not found", "unknownhost", "dns")) ||
            lower.contains("no longer available") ||
            lower.contains("removed") ||
            lower.contains("deleted")
        ) {
            val action = if (isHttpUrl) DownloadErrorAction.OPEN_IN_BROWSER else DownloadErrorAction.NONE
            val actionLabel = if (isHttpUrl) s.errorCheckInBrowser else null
            return DownloadErrorInfo(
                category = DownloadErrorCategory.NOT_AVAILABLE,
                summary = s.errorGoneSummary,
                action = action,
                actionLabel = actionLabel,
                helpTitle = s.errorGoneTitle,
                helpSteps = listOf(
                    s.errorGoneStepCheck,
                    s.errorGoneStepReplace,
                ),
                technicalDetails = diagnostic ?: DownloadErrorCategory.NOT_AVAILABLE.name,
            )
        }

        // 5. Temporary connection or server failures (429, 5xx, timeout, network, socket, dns)
        if (
            status == 429 ||
            status == 500 ||
            status == 502 ||
            status == 503 ||
            status == 504 ||
            lower.contains("timeout") ||
            lower.contains("timed out") ||
            lower.contains("connection") ||
            lower.contains("network") ||
            lower.contains("socket") ||
            containsAny("dns", "host not found", "unknownhost", "failed to resolve", "unable to resolve") ||
            lower.contains("unreachable") ||
            lower.contains("reset") ||
            lower.contains("eof") ||
            lower.contains("too many requests") ||
            lower.contains("temporarily")
        ) {
            return DownloadErrorInfo(
                category = DownloadErrorCategory.TEMPORARY_FAILURE,
                summary = s.errorTempSummary,
                action = DownloadErrorAction.RETRY,
                actionLabel = s.retry,
                helpTitle = s.errorTempTitle,
                helpSteps = listOf(
                    s.errorTempStepCheck,
                    s.errorTempStepWait,
                ),
                technicalDetails = diagnostic ?: DownloadErrorCategory.TEMPORARY_FAILURE.name,
            )
        }

        // 6. Fallback
        return DownloadErrorInfo(
            category = DownloadErrorCategory.UNKNOWN,
            summary = s.errorUnknownSummary,
            action = DownloadErrorAction.RETRY,
            actionLabel = s.retry,
            helpTitle = s.errorUnknownTitle,
            helpSteps = listOf(
                s.errorUnknownStepRetry,
                s.errorUnknownStepDetails,
            ),
            technicalDetails = diagnostic ?: DownloadErrorCategory.UNKNOWN.name,
        )
    }

    private fun containsHttpCode(lower: String, code: Int): Boolean =
        httpStatus.find(lower)?.groupValues?.get(1)?.toIntOrNull() == code
}

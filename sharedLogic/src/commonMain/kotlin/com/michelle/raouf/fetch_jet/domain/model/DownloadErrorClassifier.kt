package com.michelle.raouf.fetch_jet.domain.model

import com.michelle.raouf.fetch_jet.core.i18n.data_provider.AppLocalization
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.EnglishProvider
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.michelle.raouf.fetch_jet.feature.http_downloader.canReplaceHttpLink
import com.tbib.kmp_localization.LocalizationManager

enum class DownloadErrorCategory {
    SIGN_IN_REQUIRED,
    ACCESS_DENIED,
    EXPIRED_LINK,
    NOT_AVAILABLE,
    TEMPORARY_FAILURE,
    UNKNOWN,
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

    fun classify(task: DownloadTask): DownloadErrorInfo? {
        if (task.status != DownloadStatus.ERROR) return null
        val isHttp = task.url.startsWith("http://", ignoreCase = true) ||
            task.url.startsWith("https://", ignoreCase = true)
        return classify(
            errorMessage = task.errorMessage,
            url = task.url,
            canRefreshLink = task.canReplaceHttpLink(),
            supportsCredentials = isHttp && task.engineType == EngineType.HTTP_DIRECT,
        )
    }

    fun classify(
        errorMessage: String?,
        url: String? = null,
        canRefreshLink: Boolean = false,
        supportsCredentials: Boolean = true,
    ): DownloadErrorInfo {
        val s = errorStrings()
        val raw = errorMessage?.trim().orEmpty()
        val lower = raw.lowercase()
        val isHttpUrl = url?.let {
            it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
        } ?: false

        // 1. Expired link (410, ExpiredLinkException, or explicit expired/signature messages)
        if (!containsHttpCode(lower, 401) && (
            containsHttpCode(lower, 410) ||
            lower.contains("expiredlink") ||
            lower.contains("link expired") ||
            lower.contains("expired") ||
            lower.contains("signature")
        )) {
            val action = if (canRefreshLink) DownloadErrorAction.REFRESH_LINK else DownloadErrorAction.RETRY
            val actionLabel = if (canRefreshLink) s.refreshLink else s.retry
            return DownloadErrorInfo(
                category = DownloadErrorCategory.EXPIRED_LINK,
                summary = s.errorExpiredSummary,
                action = action,
                actionLabel = actionLabel,
                helpTitle = s.errorExpiredTitle,
                helpSteps = listOf(
                    if (canRefreshLink) s.errorExpiredStepRefresh
                    else s.errorExpiredStepCopy,
                    s.errorExpiredStepTokens,
                ),
                technicalDetails = raw.ifEmpty { "Expired link" },
            )
        }

        // 2. Sign-in required (401 or explicit auth/login/cookie requirement)
        if (
            containsHttpCode(lower, 401) ||
            lower.contains("unauthorized") ||
            lower.contains("authentication required") ||
            lower.contains("sign in") ||
            lower.contains("login required") ||
            lower.contains("cookies required")
        ) {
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
                technicalDetails = raw.ifEmpty { "HTTP 401 / Authentication required" },
            )
        }

        // 3. Generic HTTP 403 / Access denied (do NOT auto-prompt for credentials)
        if (
            containsHttpCode(lower, 403) ||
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
                technicalDetails = raw.ifEmpty { "HTTP 403 Forbidden" },
            )
        }

        // 4. File no longer available (404, 451, not found, removed)
        if (
            containsHttpCode(lower, 404) ||
            containsHttpCode(lower, 451) ||
            lower.contains("not found") ||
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
                technicalDetails = raw.ifEmpty { "HTTP 404 Not Found" },
            )
        }

        // 5. Temporary connection or server failures (429, 5xx, timeout, network, socket, dns)
        if (
            containsHttpCode(lower, 429) ||
            containsHttpCode(lower, 500) ||
            containsHttpCode(lower, 502) ||
            containsHttpCode(lower, 503) ||
            containsHttpCode(lower, 504) ||
            lower.contains("timeout") ||
            lower.contains("timed out") ||
            lower.contains("connection") ||
            lower.contains("network") ||
            lower.contains("socket") ||
            lower.contains("dns") ||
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
                technicalDetails = raw.ifEmpty { "Temporary network/server failure" },
            )
        }

        // 6. Fallback
        return DownloadErrorInfo(
            category = DownloadErrorCategory.UNKNOWN,
            summary = if (raw.isNotEmpty()) raw else s.errorUnknownSummary,
            action = DownloadErrorAction.RETRY,
            actionLabel = s.retry,
            helpTitle = s.errorUnknownTitle,
            helpSteps = listOf(
                s.errorUnknownStepRetry,
                s.errorUnknownStepDetails,
            ),
            technicalDetails = raw.ifEmpty { "Unknown error" },
        )
    }

    private fun containsHttpCode(lower: String, code: Int): Boolean {
        val pattern = Regex("""\b(?:http(?:/\d+(?:\.\d+)?)?(?:\s+error)?|status(?:\s+code)?)\s*[:=]?\s*$code\b""")
        return pattern.containsMatchIn(lower)
    }
}

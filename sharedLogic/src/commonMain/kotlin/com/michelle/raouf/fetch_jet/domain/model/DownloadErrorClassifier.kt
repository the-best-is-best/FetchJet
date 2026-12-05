package com.michelle.raouf.fetch_jet.domain.model

import com.michelle.raouf.fetch_jet.feature.http_downloader.canReplaceHttpLink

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
            DownloadErrorAction.RETRY -> "$summary Try again."
            DownloadErrorAction.REFRESH_LINK -> "$summary Refresh the link."
            DownloadErrorAction.OPEN_CREDENTIALS -> "$summary Open Credential settings."
            DownloadErrorAction.OPEN_IN_BROWSER -> if (category == DownloadErrorCategory.ACCESS_DENIED) {
                summary
            } else {
                "$summary Check the link in your browser."
            }
            DownloadErrorAction.NONE -> summary
        }
}

object DownloadErrorClassifier {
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
            val actionLabel = if (canRefreshLink) "Refresh link" else "Retry"
            return DownloadErrorInfo(
                category = DownloadErrorCategory.EXPIRED_LINK,
                summary = "This download link has expired.",
                action = action,
                actionLabel = actionLabel,
                helpTitle = "Expired download link",
                helpSteps = listOf(
                    if (canRefreshLink) "Use Refresh link to fetch a fresh download URL from the source page."
                    else "Open the source page in your browser and copy a fresh download link.",
                    "If the site uses short-lived tokens, start the download promptly after opening the link.",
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
            val actionLabel = if (supportsCredentials) "Credential settings" else "Open in browser"
            return DownloadErrorInfo(
                category = DownloadErrorCategory.SIGN_IN_REQUIRED,
                summary = "Sign-in is required to download this file.",
                action = action,
                actionLabel = actionLabel,
                helpTitle = "Sign-in required",
                helpSteps = listOf(
                    if (supportsCredentials) "Open Credential settings to sign in or add site credentials."
                    else "Sign in to the website in your browser first.",
                    "After signing in, retry or re-capture the download.",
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
            val actionLabel = if (isHttpUrl) "Check in browser" else null
            return DownloadErrorInfo(
                category = DownloadErrorCategory.ACCESS_DENIED,
                summary = "The server refused access. Try checking the link in your browser.",
                action = action,
                actionLabel = actionLabel,
                helpTitle = "Server refused access",
                helpSteps = listOf(
                    "Open the link in your browser to see if the site shows a verification check or restriction.",
                    "If the link works in your browser, start or re-capture the download from there.",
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
            val actionLabel = if (isHttpUrl) "Check in browser" else null
            return DownloadErrorInfo(
                category = DownloadErrorCategory.NOT_AVAILABLE,
                summary = "This file is no longer available on the server.",
                action = action,
                actionLabel = actionLabel,
                helpTitle = "File not available",
                helpSteps = listOf(
                    "Check the source page in your browser to see if the file was moved or removed.",
                    "If a new link is available, replace the download link.",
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
                summary = "A temporary connection or server error interrupted the download.",
                action = DownloadErrorAction.RETRY,
                actionLabel = "Retry",
                helpTitle = "Temporary connection or server error",
                helpSteps = listOf(
                    "Check your internet connection and try again.",
                    "If the server is busy, wait a moment before retrying.",
                ),
                technicalDetails = raw.ifEmpty { "Temporary network/server failure" },
            )
        }

        // 6. Fallback
        return DownloadErrorInfo(
            category = DownloadErrorCategory.UNKNOWN,
            summary = if (raw.isNotEmpty()) raw else "The download failed.",
            action = DownloadErrorAction.RETRY,
            actionLabel = "Retry",
            helpTitle = "Download failed",
            helpSteps = listOf(
                "Try resuming or retrying the download.",
                "If the problem persists, check the technical details or open the link in your browser.",
            ),
            technicalDetails = raw.ifEmpty { "Unknown error" },
        )
    }

    private fun containsHttpCode(lower: String, code: Int): Boolean {
        val pattern = Regex("""\b(?:http(?:/\d+(?:\.\d+)?)?(?:\s+error)?|status(?:\s+code)?)\s*[:=]?\s*$code\b""")
        return pattern.containsMatchIn(lower)
    }
}

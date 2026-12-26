package com.michelle.raouf.fetch_jet.core.telemetry

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class UsagePingPolicyTest {
    @Test fun disabledStartupDoesNotReadOrSendAnything() = runBlocking {
        var calls = 0
        val runner = UsagePingRunner(
            enabled = { false },
            platform = { calls++; "windows" },
            day = { calls++; 100L },
            read = { calls++; null to -1L },
            newId = { calls++; "synthetic-id" },
            post = { _, _ -> calls++; true },
            write = { _, _ -> calls++ },
        )
        runner.sendIfDue()
        assertEquals(0, calls)
    }

    @Test fun optOutAfterReadingStateStopsBeforeIdOrPost() = runBlocking {
        var enabled = true
        var idCalls = 0
        var posts = 0
        var writes = 0
        val runner = UsagePingRunner({ enabled }, { "windows" }, { 100L },
            { enabled = false; null to -1L }, { idCalls++; "synthetic-id" },
            { _, _ -> posts++; true }, { _, _ -> writes++ })
        runner.sendIfDue()
        assertEquals(0, idCalls)
        assertEquals(0, posts)
        assertEquals(0, writes)
    }

    @Test fun disabledRetryDoesNotPostAgain() = runBlocking {
        var enabled = true
        var posts = 0
        var saved = null as String? to -1L
        val runner = UsagePingRunner({ enabled }, { "linux" }, { 100L }, { saved },
            { "synthetic-id" }, { _, _ -> posts++; false }, { id, day -> saved = id to day })
        runner.sendIfDue()
        assertEquals(1, posts)
        enabled = false
        runner.sendIfDue()
        assertEquals(1, posts)
    }

    @Test fun environmentExclusionStillPreventsTelemetry() = runBlocking {
        var calls = 0
        val runner = UsagePingRunner({ true }, { null }, { calls++; 100L },
            { calls++; null to -1L }, { calls++; "synthetic-id" },
            { _, _ -> calls++; true }, { _, _ -> calls++ })
        runner.sendIfDue()
        assertEquals(0, calls)
    }

    @Test fun enabledSuccessSendsOnlyOncePerDay() = runBlocking {
        var posts = 0
        var day = 100L
        var saved = null as String? to -1L
        val runner = UsagePingRunner({ true }, { "macos" }, { day }, { saved }, { "synthetic-id" },
            { _, _ -> posts++; true }, { id, sentDay -> saved = id to sentDay })
        runner.sendIfDue()
        runner.sendIfDue()
        assertEquals(1, posts)
        day++
        runner.sendIfDue()
        assertEquals(2, posts)
    }

    @Test fun missingPreferencePreservesExistingDefaultAndCorruptFailsClosed() {
        assertEquals(true, decodeUsageStatisticsPreference(null))
        assertEquals(true, decodeUsageStatisticsPreference("true"))
        assertEquals(false, decodeUsageStatisticsPreference("false"))
        assertEquals(false, decodeUsageStatisticsPreference("broken"))
    }
}

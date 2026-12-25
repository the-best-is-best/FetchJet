package com.michelle.raouf.fetch_jet.core.update

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.core.filesystem.PrivateFolder
import com.michelle.raouf.fetch_jet.platform.desktop.DesktopOs
import com.michelle.raouf.fetch_jet.platform.desktop.HostHooks
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import okio.Path.Companion.toPath

class WindowsUpdatePreflightTest {
    @Test fun missingAndMalformedSignatureFailForBothPathSeparators() {
        val folder = DesktopOs.tempDir().trimEnd('\\', '/') + "\\fj update test ${Random.nextLong().toULong()}"
        assertTrue(PrivateFolder.ensure(folder))
        val update = "$folder\\fixture.exe"
        try {
            assertTrue(DesktopOs.writeText(update, "inert test data, not an executable"))
            for (path in listOf(update, update.replace('\\', '/'))) {
                val missing = assertFailsWith<IllegalStateException> { checkUpdateFileBeforeInstall(path) }
                assertTrue(missing.message.orEmpty().contains("signature"), missing.message)
                val invalid = assertFailsWith<IllegalStateException> { checkUpdateFileBeforeInstall(path, "not-base64") }
                assertTrue(invalid.message.orEmpty().contains("signature"), invalid.message)
            }
            assertTrue(DesktopOs.writeText("$update.sig", "not-base64"))
            assertTrue(assertFailsWith<IllegalStateException> {
                checkUpdateFileBeforeInstall(update)
            }.message.orEmpty().contains("signature"))
            assertTrue(DesktopOs.readText(update)!!.contains("inert test data"))
        } finally {
            AppFileSystem.deleteRecursively(folder.toPath(), mustExist = false)
        }
    }

    @Test fun portableInvalidSignaturePreservesStaging() {
        val root = DesktopOs.tempDir().trimEnd('\\', '/') + "\\fj portable test ${Random.nextLong().toULong()}"
        val staging = "$root\\${PortableUpdater.STAGING}"
        val keep = "$staging\\keep.txt"
        val archive = "$root\\update.zip"
        assertTrue(PrivateFolder.ensure(root))
        try {
            assertTrue(DesktopOs.createDirectories(staging))
            assertTrue(DesktopOs.writeText(keep, "existing staging data"))
            assertTrue(DesktopOs.writeText(archive, "inert invalid zip"))
            assertTrue(DesktopOs.writeText("$archive.sig", "invalid-signature"))
            val failure = assertFailsWith<IllegalStateException> { PortableUpdater.unpack(archive, root) }
            assertTrue(failure.message.orEmpty().contains("signature"), failure.message)
            assertEquals("existing staging data", DesktopOs.readText(keep))
            assertEquals("inert invalid zip", DesktopOs.readText(archive))
        } finally {
            AppFileSystem.deleteRecursively(root.toPath(), mustExist = false)
        }
    }

    @Test fun lateVerificationFailsClosedBeforeAnyLaunch() {
        val oldExit = HostHooks.requestExit
        val oldAfter = HostHooks.afterShutdown
        var requested = false
        var checks = 0
        try {
            HostHooks.requestExit = { requested = true }
            HostHooks.afterShutdown = null
            WindowsUpdater.runAfterExit(listOf("nonexistent-fixture-never-launch.exe"), DesktopOs.tempDir(), emptyMap(), "test") {
                checks++
                error("fixture changed before launch")
            }
            assertTrue(requested)
            assertEquals(0, checks)
            val deferred = checkNotNull(HostHooks.afterShutdown)
            assertEquals("fixture changed before launch", assertFailsWith<IllegalStateException> { deferred() }.message)
            assertEquals(1, checks)
        } finally {
            HostHooks.requestExit = oldExit
            HostHooks.afterShutdown = oldAfter
        }
    }
}
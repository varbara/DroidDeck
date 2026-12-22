package com.droiddeck.launcher

import android.app.Activity
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.compose.ui.geometry.Rect
import com.droiddeck.launcher.frontend.AutoComponents
import com.droiddeck.launcher.runtime.LinuxRuntime
import com.droiddeck.launcher.session.ExperimentalProtons
import com.droiddeck.launcher.session.ProtonExtras
import com.droiddeck.launcher.session.SessionSnapshots
import com.droiddeck.launcher.session.SessionState
import com.droiddeck.launcher.session.SessionPhase
import com.droiddeck.launcher.session.LoadingState
import com.droiddeck.launcher.ui.LaunchOrigin
import com.droiddeck.launcher.ui.Motion
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class ProtonMenuAutoTest {
    private val online = AutoComponents.online
    private val constrained = AutoComponents.unfavourable
    private val firstRunHeldBack = AutoComponents.firstRunHeldBack
    private lateinit var activity: Activity
    private lateinit var menu: ProtonMenu
    private lateinit var root: File
    private val attempts = mutableListOf<String>()
    private var idle = true

    @Before fun setup() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        root = LinuxRuntime.rootDir(activity)
        for (path in listOf("usr/bin/gamescope", "usr/local/bin/droiddeck-session", "opt/android-host/proot", "opt/android-host/loader")) {
            File(root, path).apply { parentFile!!.mkdirs(); writeText("") }
        }
        AutoComponents.online = { true }
        AutoComponents.unfavourable = { false }
        AutoComponents.firstRunHeldBack = { false }
        SessionState.running = false
        SessionState.phase = SessionPhase.IDLE
        SessionState.stopRequested = false
        ProtonMenu.tidyLeft = emptySet()
        LaunchOrigin.take()
        LaunchOrigin.flooding = null
        val latest = JSONObject()
        for (tool in ProtonExtras.tools) latest.put(tool.id, JSONObject()
            .put("tag", "${tool.prefix}-11-12").put("at", System.currentTimeMillis()))
        File(activity.filesDir, "proton-latest.json").writeText(latest.toString())
        prefetching().clear()
        menu = ProtonMenu(activity, Handler(Looper.getMainLooper())) { idle }
        menu.protonBusyId = null
        menu.protonProblem = null
        menu.protonStage = null
        menu.protonPercent = -1
        menu.experimentalRefresh = { emptyList() }
        menu.prefetcher = { _, _ -> null }
        menu.installer = { tool, progress ->
            progress("Installing ${tool.name}", 50)
            install("${tool.prefix}-11-12")
            null
        }
    }

    @After fun reset() {
        menu.protonBusyId = null
        menu.protonProblem = null
        menu.protonStage = null
        menu.protonPercent = -1
        AutoComponents.online = online
        AutoComponents.unfavourable = constrained
        AutoComponents.firstRunHeldBack = firstRunHeldBack
        SessionState.running = false
        SessionState.savingSnapshot = false
        SessionState.phase = SessionPhase.IDLE
        SessionState.stopRequested = false
        SessionSnapshots.hostDir(activity).deleteRecursively()
        ProtonMenu.tidyLeft = emptySet()
        LaunchOrigin.take()
        LaunchOrigin.flooding = null
    }

    private fun install(name: String): File = File(root, "root/.local/share/Steam/compatibilitytools.d/$name").apply {
        mkdirs()
        File(this, "toolmanifest.vdf").writeText("\"manifest\" { \"commandline\" \"/proton %verb%\" }")
        File(this, "compatibilitytool.vdf").writeText("\"from_oslist\" \"windows\"")
        File(this, "proton").apply { writeText(""); setExecutable(true) }
    }

    private fun prerelease(tag: String) = ExperimentalProtons.Release(tag, "$tag.tar.xz", "https://github.com/o/r/releases/download/$tag/$tag.tar.xz", null, 1L)

    private fun recreatedMenu(refreshes: AtomicInteger, tag: String) = ProtonMenu(activity, Handler(Looper.getMainLooper())) { idle }.apply {
        installer = menu.installer
        latestCheck = { false }
        experimentalRefresh = {
            refreshes.incrementAndGet()
            listOf(prerelease(tag))
        }
    }

    @Test
    fun aRecreatedMenuJoinsTheRunningRefresh() {
        idle = false
        val started = CountDownLatch(1)
        val gate = CountDownLatch(1)
        val refreshes = AtomicInteger()
        menu.latestCheck = { false }
        menu.experimentalRefresh = {
            started.countDown()
            gate.await(5, TimeUnit.SECONDS)
            listOf(prerelease("first"))
        }
        menu.checkUpdates()
        assertTrue(started.await(5, TimeUnit.SECONDS))
        val recreated = recreatedMenu(refreshes, "second")
        recreated.checkUpdates()
        gate.countDown()
        waitUntil { recreated.experimentalReleases.map { it.tag } == listOf("first") }
        assertEquals(0, refreshes.get())
        recreated.checkUpdates()
        waitUntil { recreated.experimentalReleases.map { it.tag } == listOf("second") }
        assertEquals(1, refreshes.get())
    }

    @Test
    fun aFinishedRefreshIsPublishedBeforeTheNextOneStarts() {
        idle = false
        val finished = CountDownLatch(1)
        val refreshes = AtomicInteger()
        menu.experimentalReleases = emptyList()
        menu.latestCheck = { false }
        menu.experimentalRefresh = {
            finished.countDown()
            listOf(prerelease("older"))
        }
        menu.checkUpdates()
        assertTrue(finished.await(5, TimeUnit.SECONDS))
        val recreated = recreatedMenu(refreshes, "newer")
        repeat(20) {
            recreated.checkUpdates()
            Thread.sleep(10)
        }
        assertEquals(0, refreshes.get())
        assertTrue(recreated.experimentalReleases.isEmpty())
        waitUntil { recreated.experimentalReleases.map { it.tag } == listOf("older") }
        recreated.checkUpdates()
        waitUntil { recreated.experimentalReleases.map { it.tag } == listOf("newer") }
        assertEquals(1, refreshes.get())
    }

    private fun waitUntil(done: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (done()) return
            Thread.sleep(10)
        }
        fail("Proton work did not finish")
    }

    private fun readyTag(id: String): String? =
        activity.getSharedPreferences("proton-auto-updates", android.content.Context.MODE_PRIVATE)
            .getString("$id.readyTag", null)

    @Suppress("UNCHECKED_CAST")
    private fun prefetching(): MutableSet<String> {
        val operation = ProtonMenu::class.java.declaredClasses.first { it.simpleName == "Operation" }
        val instance = operation.getDeclaredField("INSTANCE").apply { isAccessible = true }.get(null)
        return operation.getDeclaredField("prefetching").apply { isAccessible = true }.get(instance) as MutableSet<String>
    }

    @Test fun aCachedCheckUpdatesOnlyInstalledFamiliesAndReplacesOlderDroidDeckProton() {
        val older = install("DroidDeck-Proton-11-11.1")
        val request = File(root, "root/.local/share/droiddeck-compat/request.json").apply {
            parentFile!!.mkdirs()
            writeText("{\"seq\":1,\"dir\":\"DroidDeck-Proton-11-11.1\",\"valve\":false}")
        }
        val before = request.readText()
        val started = CountDownLatch(1)
        val gate = CountDownLatch(1)
        menu.prefetcher = { _, _ ->
            started.countDown()
            gate.await(5, TimeUnit.SECONDS)
            null
        }
        assertFalse(ProtonExtras.checkLatest(activity))
        menu.checkUpdates()
        assertTrue(started.await(5, TimeUnit.SECONDS))
        assertNull(menu.protonBusyId)
        gate.countDown()
        waitUntil { readyTag("droiddeck") == "DroidDeck-Proton-11-12" && prefetching().isEmpty() }
        menu.ensureAutoUpdates()
        waitUntil { menu.protonRows.singleOrNull { it.id == "droiddeck" }?.installed == "DroidDeck-Proton-11-12" && menu.protonBusyId == null && !older.exists() }
        assertEquals(listOf("DroidDeck-Proton-11-12"), ProtonExtras.installedAll(activity, ProtonExtras.tools.first { it.id == "droiddeck" }))
        assertEquals(before, request.readText())
        assertTrue(ProtonExtras.installedAll(activity, ProtonExtras.tools.first { it.id == "ge" }).isEmpty())
        assertTrue(ProtonExtras.installedAll(activity, ProtonExtras.tools.first { it.id == "cachyos" }).isEmpty())
    }

    @Test fun downloadsWaitForTheSessionNetworkPowerAndOtherInstallWork() {
        install("DroidDeck-Proton-11-11.1")
        menu.prefetcher = { tool, _ -> attempts.add(tool.id); "failed" }
        SessionState.running = true
        menu.ensureAutoUpdates()
        SessionState.running = false
        AutoComponents.online = { false }
        menu.ensureAutoUpdates()
        AutoComponents.online = { true }
        AutoComponents.unfavourable = { true }
        menu.ensureAutoUpdates()
        AutoComponents.unfavourable = { false }
        idle = false
        menu.ensureAutoUpdates()
        assertNull(menu.protonBusyId)
        assertTrue(attempts.isEmpty())
        idle = true
        menu.ensureAutoUpdates()
        waitUntil { attempts.isNotEmpty() && prefetching().isEmpty() }
        assertNull(menu.protonBusyId)
        assertEquals(listOf("droiddeck"), attempts)
    }

    private fun savedSession(id: String) = File(SessionSnapshots.hostDir(activity), id).apply {
        mkdirs()
        File(this, "set").writeText("saved")
        File(this, "meta.json").writeText(JSONObject().put("build", BuildConfig.SOURCE_COMMIT).put("savedAt", 1L).toString())
    }

    @Test fun aSavedSessionKeepsItsProtonBuildUntilItIsGone() {
        val older = install("DroidDeck-Proton-11-11.1")
        menu.installer = { tool, _ -> attempts.add(tool.id); install("${tool.prefix}-11-12"); null }
        val slot = savedSession("fA")
        assertTrue(SessionSnapshots.any(activity))
        menu.ensureAutoUpdates()
        assertNull(menu.protonBusyId)
        assertTrue(attempts.isEmpty())
        // a build installed by hand meanwhile stays beside the saved session's one, and the tidy waits too
        install("DroidDeck-Proton-11-12")
        menu.ensureAutoUpdates()
        assertNull(menu.protonBusyId)
        assertTrue(older.isDirectory)
        // the window between the session's end and its slot being in place counts as saved as well
        slot.deleteRecursively()
        SessionState.savingSnapshot = true
        menu.ensureAutoUpdates()
        assertNull(menu.protonBusyId)
        assertTrue(older.isDirectory)
        SessionState.savingSnapshot = false
        menu.ensureAutoUpdates()
        waitUntil { menu.protonBusyId == null && !older.exists() }
        assertEquals(listOf("DroidDeck-Proton-11-12"), ProtonExtras.installedAll(activity, ProtonExtras.tools.first { it.id == "droiddeck" }))
        assertTrue(attempts.isEmpty())
    }

    @Test fun aTidyThatCannotFinishDoesNotHoldBackUpdatesOrRepeat() {
        val older = install("DroidDeck-Proton-11-11.2")
        File(older, "user_settings.py").writeText("mine")
        // carrying the settings over fails: the older build is kept
        java.nio.file.Files.createSymbolicLink(File(install("DroidDeck-Proton-11-12"), "user_settings.py").toPath(),
            File(root, "missing/dir/user_settings.py").toPath())
        install("GE-Proton11-11")
        menu.prefetcher = { tool, _ -> attempts.add(tool.id); "failed" }
        menu.ensureAutoUpdates()
        waitUntil { menu.protonBusyId == null && attempts.isNotEmpty() && prefetching().isEmpty() }
        assertTrue(older.isDirectory)
        assertEquals(setOf("DroidDeck-Proton-11-11.2"), ProtonMenu.tidyLeft)
        assertEquals(listOf("ge"), attempts)
        attempts.clear()
        // the same builds are not tidied again on the next call
        menu.ensureAutoUpdates()
        assertNotEquals(ProtonExtras.OWN, menu.protonBusyId)
        waitUntil { menu.protonBusyId == null && prefetching().isEmpty() }
        assertTrue(older.isDirectory)
        assertTrue(attempts.isEmpty())
    }

    @Test fun aFinishedInstallStartsTheComponentCheckAndAFailedOneDoesNot() {
        var checks = 0
        val watched = ProtonMenu(activity, Handler(Looper.getMainLooper()), onInstalled = { checks++ }) { idle }
        watched.installer = { tool, _ -> install("${tool.prefix}-11-12"); null }
        watched.installProton("droiddeck")
        waitUntil { watched.protonBusyId == null && checks == 1 }
        assertEquals(1, checks)
        watched.installer = { _, _ -> "failed" }
        watched.installProton("ge")
        waitUntil { watched.protonBusyId == null }
        assertEquals(1, checks)
    }

    @Test fun aFailedUpdateDoesNotLoopOrBlockOtherInstalledFamilies() {
        val ge = install("GE-Proton11-11")
        install("DroidDeck-Proton-11-11.1")
        val installs = mutableListOf<String>()
        menu.prefetcher = { tool, _ ->
            attempts.add(tool.id)
            if (tool.id == "ge") "download failed" else null
        }
        menu.installer = { tool, _ ->
            installs.add(tool.id)
            install("${tool.prefix}-11-12")
            null
        }
        menu.ensureAutoUpdates()
        waitUntil { attempts == listOf("ge") && prefetching().isEmpty() }
        assertNull(menu.protonBusyId)
        assertTrue(ge.isDirectory)
        menu.ensureAutoUpdates()
        waitUntil { readyTag("droiddeck") == "DroidDeck-Proton-11-12" && prefetching().isEmpty() }
        assertEquals(listOf("ge", "droiddeck"), attempts)
        assertTrue(installs.isEmpty())
        menu.ensureAutoUpdates()
        waitUntil { installs == listOf("droiddeck") && menu.protonBusyId == null }
        assertEquals(listOf("ge", "droiddeck"), attempts)
        assertEquals(listOf("DroidDeck-Proton-11-12"), ProtonExtras.installedAll(activity, ProtonExtras.tools.first { it.id == "droiddeck" }))
        assertNull(readyTag("droiddeck"))
        assertNull(menu.protonStage)
        assertEquals(-1, menu.protonPercent)
    }

    @Test fun anUninstalledRuntimeOrCurrentProtonDoesNotStartADownload() {
        install("DroidDeck-Proton-11-12")
        menu.installer = { tool, _ -> attempts.add(tool.id); null }
        menu.ensureAutoUpdates()
        assertTrue(attempts.isEmpty())
        install("GE-Proton11-11")
        File(root, "usr/bin/gamescope").delete()
        menu.ensureAutoUpdates()
        assertTrue(attempts.isEmpty())
        assertNull(menu.protonBusyId)
    }

    @Test fun aFailedReleaseIsNotRetriedAfterRecreatingTheLauncher() {
        install("DroidDeck-Proton-11-11.1")
        menu.prefetcher = { tool, _ -> attempts.add(tool.id); "failed" }
        menu.ensureAutoUpdates()
        waitUntil { attempts == listOf("droiddeck") && prefetching().isEmpty() }
        val recreated = Robolectric.buildActivity(Activity::class.java).setup().get()
        val next = ProtonMenu(recreated, Handler(Looper.getMainLooper()))
        val retried = CountDownLatch(1)
        next.prefetcher = { tool, _ -> attempts.add(tool.id); retried.countDown(); "failed" }
        next.installer = { tool, _ -> attempts.add(tool.id); "failed" }
        next.ensureAutoUpdates()
        assertFalse(retried.await(200, TimeUnit.MILLISECONDS))
        assertNull(next.protonBusyId)
        assertEquals(listOf("droiddeck"), attempts)
    }

    @Test fun automaticUpdatesWaitForEveryNonEndedSessionPhaseEvenWhenRunningIsFalse() {
        install("DroidDeck-Proton-11-11.1")
        menu.prefetcher = { tool, _ -> attempts.add(tool.id); null }
        for (phase in SessionPhase.entries.filter { it != SessionPhase.IDLE && it != SessionPhase.FAILED }) {
            SessionState.phase = phase
            menu.ensureAutoUpdates()
            assertNull("Must wait during $phase", menu.protonBusyId)
        }
        assertTrue(attempts.isEmpty())
        SessionState.phase = SessionPhase.FAILED
        menu.ensureAutoUpdates()
        waitUntil { attempts == listOf("droiddeck") && readyTag("droiddeck") == "DroidDeck-Proton-11-12" && prefetching().isEmpty() }
        assertNull(menu.protonBusyId)
        assertEquals("DroidDeck-Proton-11-11.1", ProtonExtras.installed(activity, ProtonExtras.tools.first { it.id == "droiddeck" }))
        menu.ensureAutoUpdates()
        waitUntil { menu.protonBusyId == null && ProtonExtras.installed(activity, ProtonExtras.tools.first { it.id == "droiddeck" }) == "DroidDeck-Proton-11-12" }
        assertNull(readyTag("droiddeck"))
    }

    @Test fun backgroundPrefetchDoesNotSetBusyIdAndInstallsOnNextIdle() {
        install("DroidDeck-Proton-11-11.1")
        val started = CountDownLatch(1)
        val gate = CountDownLatch(1)
        val installs = mutableListOf<String>()
        menu.prefetcher = { _, _ ->
            started.countDown()
            gate.await(5, TimeUnit.SECONDS)
            null
        }
        menu.installer = { tool, _ ->
            installs.add(tool.id)
            install("${tool.prefix}-11-12")
            null
        }
        menu.ensureAutoUpdates()
        assertTrue(started.await(5, TimeUnit.SECONDS))
        assertNull(menu.protonBusyId)
        assertNull(readyTag("droiddeck"))
        gate.countDown()
        waitUntil { readyTag("droiddeck") == "DroidDeck-Proton-11-12" && prefetching().isEmpty() }
        assertNull(menu.protonBusyId)
        assertTrue(installs.isEmpty())
        menu.ensureAutoUpdates()
        waitUntil {
            installs == listOf("droiddeck") && menu.protonBusyId == null &&
                readyTag("droiddeck") == null &&
                ProtonExtras.installedAll(activity, ProtonExtras.tools.first { it.id == "droiddeck" }) == listOf("DroidDeck-Proton-11-12")
        }
        assertEquals(listOf("droiddeck"), installs)
    }

    @Test fun droidDeckProtonIsInstalledWhenMissingUnlessTheUserRemovedIt() {
        menu.installer = { tool, _ -> attempts.add(tool.id); install("${tool.prefix}-11-12"); null }
        ProtonExtras.setDeclined(activity, true)
        menu.ensureAutoUpdates()
        assertNull(menu.protonBusyId)
        assertTrue(attempts.isEmpty())
        ProtonExtras.setDeclined(activity, false)
        menu.ensureAutoUpdates()
        waitUntil { menu.protonBusyId == null }
        assertEquals(listOf("droiddeck"), attempts)
        assertEquals("DroidDeck-Proton-11-12", ProtonExtras.installed(activity, ProtonExtras.tools.first { it.id == "droiddeck" }))
        assertTrue(ProtonExtras.installedAll(activity, ProtonExtras.tools.first { it.id == "ge" }).isEmpty())
        menu.removeProton("droiddeck")
        waitUntil { menu.protonBusyId == null }
        assertTrue(ProtonExtras.declined(activity))
        menu.installer = { _, _ -> "failed" }
        menu.installProton("droiddeck")
        waitUntil { menu.protonBusyId == null }
        assertTrue(ProtonExtras.declined(activity))
        menu.installer = { tool, _ -> install("${tool.prefix}-11-12"); null }
        menu.installProton("droiddeck")
        waitUntil { menu.protonBusyId == null }
        assertFalse(ProtonExtras.declined(activity))
    }

    @Test fun aPendingAnimatedLaunchPreventsAnAutomaticInstall() {
        install("DroidDeck-Proton-11-11.1")
        val launcher = Robolectric.buildActivity(FrontEndActivity::class.java).get()
        val protons = ReflectionHelpers.getField<ProtonMenu>(launcher, "protons")
        protons.installer = { tool, _ -> attempts.add(tool.id); "failed" }
        protons.prefetcher = { tool, _ -> attempts.add(tool.id); "failed" }
        Motion.refresh(launcher)
        LaunchOrigin.mark(Rect(0f, 0f, 100f, 100f), "game")
        launcher.startActivity(Intent(launcher, SessionActivity::class.java))
        assertNotNull(ReflectionHelpers.callInstanceMethod<Any?>(launcher, "getFlood"))
        assertNull(shadowOf(launcher).nextStartedActivity)
        protons.ensureAutoUpdates()
        assertNull(protons.protonBusyId)
        assertTrue(attempts.isEmpty())
    }

    @Test fun anAnimatedLaunchRechecksTheProtonInstallGuardBeforeStarting() {
        val launcher = Robolectric.buildActivity(FrontEndActivity::class.java).get()
        Motion.refresh(launcher)
        LaunchOrigin.mark(Rect(0f, 0f, 100f, 100f), "game")
        launcher.startActivity(Intent(launcher, SessionActivity::class.java))
        val pending = requireNotNull(ReflectionHelpers.callInstanceMethod<Any?>(launcher, "getFlood"))
        ReflectionHelpers.getField<ProtonMenu>(launcher, "protons").protonBusyId = "droiddeck"
        FrontEndActivity::class.java.getDeclaredMethod("launchFlooded", pending.javaClass)
            .apply { isAccessible = true }.invoke(launcher, pending)
        assertNull(shadowOf(launcher).nextStartedActivity)
        assertNull(ReflectionHelpers.callInstanceMethod<Any?>(launcher, "getFlood"))
        assertNull(LaunchOrigin.flooding)
    }

    @Test fun aCancellationDuringTeardownCannotPublishIdleEarly() {
        val session = watchCancellation(SessionPhase.STOPPING)
        assertEquals(SessionPhase.STOPPING, SessionState.phase)
        assertTrue(SessionState.stopRequested)
        assertFalse(session.isFinishing)
    }

    @Test fun cancellationBeforeSessionStartupStillFinishesTheActivity() {
        val session = watchCancellation(SessionPhase.PREPARING)
        assertEquals(SessionPhase.IDLE, SessionState.phase)
        assertFalse(SessionState.stopRequested)
        assertTrue(session.isFinishing)
    }

    private fun watchCancellation(phase: SessionPhase): SessionActivity {
        val session = Robolectric.buildActivity(SessionActivity::class.java).get()
        ReflectionHelpers.setField(session, "loading", LoadingState(session).apply { visible = false })
        SessionState.phase = phase
        SessionState.stopRequested = true
        try {
            ReflectionHelpers.callInstanceMethod<Void>(session, "watchSession")
            shadowOf(Looper.getMainLooper()).idle()
        } finally {
            ReflectionHelpers.setField(session, "watching", false)
            shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)
        }
        return session
    }
}

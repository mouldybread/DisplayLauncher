package com.tpn.displaylauncher.esphome.entities

import com.tpn.displaylauncher.ActionResult
import com.tpn.displaylauncher.AppInfo
import com.tpn.displaylauncher.LauncherActions
import com.tpn.displaylauncher.esphome.protocol.MessageDecoder
import com.tpn.displaylauncher.esphome.protocol.TextCommandRequest
import com.tpn.displaylauncher.esphome.protocol.TextStateResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NextIntentTest {

    private class RecordingActions : LauncherActions {
        data class IntentCall(val packageName: String, val action: String?, val data: String?)

        val plain = mutableListOf<String>()
        val intents = mutableListOf<IntentCall>()

        override val apkDir: File = File("apk")
        override fun getInstalledApps(): List<AppInfo> = emptyList()
        override fun launchApp(packageName: String): ActionResult {
            plain.add(packageName)
            return ActionResult.Done
        }
        override fun launchAppWithIntent(
            packageName: String,
            action: String?,
            data: String?,
            extras: Map<String, Any>?
        ): ActionResult {
            intents.add(IntentCall(packageName, action, data))
            return ActionResult.Done
        }
        override fun uninstallApp(packageName: String): ActionResult = ActionResult.Done
        override fun installApkFromFile(apkFile: File): ActionResult = ActionResult.Done
        override fun installerPackages(): Set<String> = setOf("com.android.packageinstaller")
        override fun cleanupOldApks() {}
    }

    private val view = """{"action":"android.intent.action.VIEW","data":"https://example.com"}"""
    private val delete = """{"action":"android.intent.action.DELETE","data":"package:com.example"}"""
    private val redirect = """{"packageName":"evil.app","data":"https://example.com"}"""

    private var now = 0L
    private var remoteOn = false
    private val actions = RecordingActions()

    private fun store() = NextIntent({ now })
    private fun backend() = LauncherBackend(actions, { remoteOn }, store())

    @Test
    fun `a valid intent is returned once`() {
        val store = store()
        assertTrue(store.set(view))
        assertNotNull(store.take())
        assertNull(store.take())
    }

    @Test
    fun `text that is not an intent object is refused and the earlier one stays`() {
        val store = store()
        assertTrue(store.set(view))
        assertFalse(store.set("not json"))
        assertFalse(store.set("[1]"))
        assertFalse(store.set("""{"action":5}"""))
        assertEquals(view, store.take())
    }

    @Test
    fun `blank text clears the intent`() {
        val store = store()
        assertTrue(store.set(view))
        assertTrue(store.set("   "))
        assertNull(store.take())
    }

    @Test
    fun `an intent expires after the timeout`() {
        val store = store()
        assertTrue(store.set(view))
        now = NextIntent.DEFAULT_TTL_MS
        assertNotNull(store.take())

        assertTrue(store.set(view))
        now += NextIntent.DEFAULT_TTL_MS + 1
        assertNull(store.take())
    }

    @Test
    fun `the package of the launch replaces one in the text`() {
        val body = NextIntent.withPackage(redirect, "good.app")!!
        assertTrue(body.contains(""""packageName":"good.app""""))
        assertFalse(body.contains("evil.app"))
    }

    @Test
    fun `a launch without an intent is a plain launch`() {
        val backend = backend()
        assertEquals(ActionResult.Done, backend.launch("com.example.app"))
        assertEquals(listOf("com.example.app"), actions.plain)
        assertTrue(actions.intents.isEmpty())
    }

    @Test
    fun `the next launch carries the intent and the one after does not`() {
        val backend = backend()
        assertTrue(backend.setNextIntent(view))

        assertEquals(ActionResult.Done, backend.launch("com.example.app"))
        assertEquals(
            listOf(RecordingActions.IntentCall("com.example.app", "android.intent.action.VIEW", "https://example.com")),
            actions.intents
        )
        assertTrue(actions.plain.isEmpty())

        backend.launch("com.example.other")
        assertEquals(listOf("com.example.other"), actions.plain)
        assertEquals(1, actions.intents.size)
    }

    @Test
    fun `a package in the text cannot redirect the launch`() {
        val backend = backend()
        assertTrue(backend.setNextIntent(redirect))
        backend.launch("good.app")
        assertEquals("good.app", actions.intents.single().packageName)
    }

    @Test
    fun `a package operation is refused while remote install is off and runs when it is on`() {
        val backend = backend()
        assertTrue(backend.setNextIntent(delete))
        assertEquals(ActionResult.Failed, backend.launch("com.example.app"))
        assertTrue(actions.intents.isEmpty())
        assertTrue(actions.plain.isEmpty())

        remoteOn = true
        assertTrue(backend.setNextIntent(delete))
        assertEquals(ActionResult.Done, backend.launch("com.example.app"))
        assertEquals(1, actions.intents.size)
    }

    @Test
    fun `the text entity sets the intent and reports no state`() {
        val backend = backend()
        val entity = TextEntity(EntityObjectIds.NEXT_INTENT, "Next launch intent") { backend.setNextIntent(it) }

        val state = entity.state() as TextStateResponse
        assertTrue(state.missingState)
        assertEquals("", state.state)

        assertEquals(CommandOutcome.DONE, entity.command(TextCommandRequest(entity.key, view)))
        backend.launch("com.example.app")
        assertEquals(1, actions.intents.size)
    }

    @Test
    fun `the text entity ignores a wrong key and an invalid intent`() {
        val backend = backend()
        val entity = TextEntity(EntityObjectIds.NEXT_INTENT, "Next launch intent") { backend.setNextIntent(it) }

        assertEquals(CommandOutcome.IGNORED, entity.command(TextCommandRequest(entity.key + 1, view)))
        assertEquals(CommandOutcome.IGNORED, entity.command(TextCommandRequest(entity.key, "not json")))
        backend.launch("com.example.app")
        assertTrue(actions.intents.isEmpty())
        assertEquals(listOf("com.example.app"), actions.plain)
    }

    @Test
    fun `the catalog lists the text entity for the real backend and its key differs from the others`() {
        val built = EntityCatalog(backend()).build()
        val ids = built.entities.map { it.objectId }
        assertTrue(EntityObjectIds.NEXT_INTENT in ids)
        assertEquals(ids.size, built.entities.map { it.key }.toSet().size)
    }

    @Test
    fun `a text command decodes from its bytes`() {
        val sent = TextCommandRequest(42, view)
        assertEquals(sent, MessageDecoder.decode(sent.type, sent.encode()))
    }
}

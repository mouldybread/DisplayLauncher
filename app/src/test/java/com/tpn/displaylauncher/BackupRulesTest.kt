package com.tpn.displaylauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** The access code and session hashes (remote_access.xml) must never be backed up or transferred. */
class BackupRulesTest {
    private val main = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
    private val androidNs = "http://schemas.android.com/apk/res/android"

    private fun parse(file: File) = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        .newDocumentBuilder().parse(file).documentElement

    private fun excludes(parent: Element): List<Pair<String, String>> {
        val nodes = parent.getElementsByTagName("exclude")
        return (0 until nodes.length).map { (nodes.item(it) as Element).let { e -> e.getAttribute("domain") to e.getAttribute("path") } }
    }

    private val expected = "sharedpref" to "${RemoteSettings.PREFS_NAME}.xml"

    @Test
    fun manifestPointsAtBothRuleFiles() {
        val app = parse(File(main, "AndroidManifest.xml")).getElementsByTagName("application").item(0) as Element
        assertEquals("@xml/backup_rules", app.getAttributeNS(androidNs, "fullBackupContent"))
        assertEquals("@xml/data_extraction_rules", app.getAttributeNS(androidNs, "dataExtractionRules"))
    }

    @Test
    fun fullBackupContentExcludesRemoteAccess() {
        assertTrue(expected in excludes(parse(File(main, "res/xml/backup_rules.xml"))))
    }

    @Test
    fun dataExtractionRulesExcludeRemoteAccessFromCloudAndTransfer() {
        val root = parse(File(main, "res/xml/data_extraction_rules.xml"))
        for (section in listOf("cloud-backup", "device-transfer")) {
            val element = root.getElementsByTagName(section).item(0) as Element
            assertTrue(section, expected in excludes(element))
        }
    }
}

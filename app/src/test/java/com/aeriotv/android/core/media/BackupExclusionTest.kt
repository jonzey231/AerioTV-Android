package com.aeriotv.android.core.media

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every DataStore that keeps encrypted sign-ins is left out of backups. Its values are encrypted with
 * a key that never leaves this device, so a restored copy on another device could not be read and
 * would leave a half-signed-in server behind.
 */
class BackupExclusionTest {
    private val sources = File("src/main/java")
    private val storeName = Regex("""preferencesDataStore\(name\s*=\s*"([^"]+)"\)""")

    private fun encryptedStores(): Set<String> = sources.walkTopDown()
        .filter { it.isFile && it.extension == "kt" }
        .map { it.readText() }
        .filter { it.contains("CredentialCipher") }
        .flatMap { text -> storeName.findAll(text).map { it.groupValues[1] } }
        .toSet()

    @Test
    fun theSearchFindsTheMediaServerStores() {
        val stores = encryptedStores()
        assertTrue("found $stores", "aerio_media_server" in stores && "aerio_seerr" in stores)
    }

    @Test
    fun legacyBackupExcludesEveryEncryptedStore() = assertExcluded("src/main/res/xml/backup_rules.xml", sections = 1)

    @Test
    fun cloudBackupAndDeviceTransferExcludeEveryEncryptedStore() =
        assertExcluded("src/main/res/xml/data_extraction_rules.xml", sections = 2)

    private fun assertExcluded(path: String, sections: Int) {
        val xml = File(path).readText()
        for (store in encryptedStores()) {
            val line = """<exclude domain="file" path="datastore/$store.preferences_pb"/>"""
            val count = xml.split(line).size - 1
            assertTrue("$path must exclude $store in $sections place(s), found $count", count == sections)
        }
    }
}

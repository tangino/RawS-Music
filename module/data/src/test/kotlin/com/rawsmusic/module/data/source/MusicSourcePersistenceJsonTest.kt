package com.rawsmusic.module.data.source

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicSourcePersistenceJsonTest {

    @Test
    fun `encode and decode lx sources preserves isPrimary flag`() {
        val primary = InstalledLxSource(
            id = "lx:primary",
            name = "主音源A",
            scriptPath = "/tmp/primary.js",
            scriptSha256 = "sha_primary",
            origin = MusicSourceOrigin.RemoteUrl,
            enabled = true,
            isPrimary = true,
            installedAtMs = 1000L,
            updatedAtMs = 2000L,
        )
        val backup = InstalledLxSource(
            id = "lx:backup",
            name = "备用音源B",
            scriptPath = "/tmp/backup.js",
            scriptSha256 = "sha_backup",
            origin = MusicSourceOrigin.LocalFile,
            enabled = true,
            isPrimary = false,
            installedAtMs = 1000L,
            updatedAtMs = 2000L,
        )

        val encoded = MusicSourcePersistenceJson.encodeLxSources(listOf(primary, backup))
        val decoded = MusicSourcePersistenceJson.decodeLxSources(encoded)

        assertEquals(2, decoded.size)
        assertTrue(decoded.first { it.id == "lx:primary" }.isPrimary)
        assertFalse(decoded.first { it.id == "lx:backup" }.isPrimary)
    }

    @Test
    fun `disabled source cannot remain primary on decode`() {
        val json = """
            [
              {
                "id": "lx:disabled",
                "name": "已停用源",
                "scriptPath": "/tmp/disabled.js",
                "scriptSha256": "sha_disabled",
                "origin": "LocalFile",
                "enabled": false,
                "isPrimary": true,
                "installedAtMs": 1000,
                "updatedAtMs": 2000
              }
            ]
        """.trimIndent()

        val decoded = MusicSourcePersistenceJson.decodeLxSources(json)
        assertEquals(1, decoded.size)
        assertFalse(decoded[0].enabled)
        assertFalse(decoded[0].isPrimary)
    }
}

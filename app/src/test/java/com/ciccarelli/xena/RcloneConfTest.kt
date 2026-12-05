package com.ciccarelli.xena

import com.ciccarelli.xena.data.RcloneConf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RcloneConfTest {
    private fun sample() = javaClass.getResource("/rclone_esempio.conf")!!.readText()

    @Test
    fun readsOnlyS3Sections() {
        val remotes = RcloneConf.s3Remotes(sample())
        assertEquals(listOf("musica-s3", "altro-s3"), remotes.map { it.name })
        val c = remotes[0]
        assertEquals("TESTACCESSKEYFINTA", c.accessKey)
        assertEquals("chiave/segreta+finta=EXAMPLE", c.secretKey)
        assertEquals("eu-west-1", c.region)
        assertEquals("s3.example.com", c.endpoint)
        assertFalse(c.toString().contains("FINTA"))
    }

    @Test
    fun readsWebDavSectionsAndRevealsPassword() {
        val remotes = RcloneConf.usableRemotes(sample())
        assertEquals(listOf("musica-s3", "altro-s3", "nas"), remotes.map { it.name })
        val d = remotes[2]
        assertTrue(d.isWebDav)
        assertEquals("https://nas.example.com/dav/", d.url)
        assertEquals("ascolto", d.user)
        assertEquals("potato", d.password)
        assertFalse(d.toString().contains("potato") || d.toString().contains("YWFh"))
    }

    /** Official vectors from rclone's fs/config/obscure/obscure_test.go. */
    @Test
    fun revealMatchesRcloneVectors() {
        assertEquals("", RcloneConf.reveal("YWFhYWFhYWFhYWFhYWFhYQ"))
        assertEquals("potato", RcloneConf.reveal("YWFhYWFhYWFhYWFhYWFhYXMaGgIlEQ"))
        assertEquals("potato", RcloneConf.reveal("YmJiYmJiYmJiYmJiYmJiYp3gcEWbAw"))
    }

    @Test(expected = RcloneConf.BadPassword::class)
    fun notObscuredPasswordIsRejected() {
        RcloneConf.reveal("corta")
    }

    @Test(expected = RcloneConf.Encrypted::class)
    fun encryptedFileIsRejected() {
        RcloneConf.parse("# Encrypted rclone configuration File\n\nRCLONE_ENCRYPT_V0:\nabcdef")
    }
}

package com.ciccarelli.xena

import com.ciccarelli.xena.data.RcloneConf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class RcloneConfTest {
    private fun sample() = javaClass.getResource("/rclone_esempio.conf")!!.readText()

    @Test
    fun readsOnlyS3Sections() {
        val remotes = RcloneConf.s3Remotes(sample())
        assertEquals(listOf("cubbit", "altro-s3"), remotes.map { it.name })
        val c = remotes[0]
        assertEquals("AKIAFINTA0000EXAMPLE", c.accessKey)
        assertEquals("chiave/segreta+finta=EXAMPLE", c.secretKey)
        assertEquals("eu-west-1", c.region)
        assertEquals("s3.cubbit.eu", c.endpoint)
        assertFalse(c.toString().contains("FINTA"))
    }

    @Test(expected = RcloneConf.Encrypted::class)
    fun encryptedFileIsRejected() {
        RcloneConf.parse("# Encrypted rclone configuration File\n\nRCLONE_ENCRYPT_V0:\nabcdef")
    }
}

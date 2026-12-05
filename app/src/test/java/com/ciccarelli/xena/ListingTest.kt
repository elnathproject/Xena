package com.ciccarelli.xena

import com.ciccarelli.xena.data.Library
import com.ciccarelli.xena.data.NaturalOrder
import com.ciccarelli.xena.source.Listing
import com.ciccarelli.xena.s3.S3Client
import com.ciccarelli.xena.source.RemoteFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ListingTest {
    private val page1 = """<?xml version="1.0" encoding="UTF-8"?>
<ListBucketResult xmlns="http://s3.amazonaws.com/doc/2006-03-01/">
  <Name>musica</Name><Prefix>Jazz/</Prefix><KeyCount>4</KeyCount><MaxKeys>1000</MaxKeys>
  <Delimiter>/</Delimiter><IsTruncated>true</IsTruncated>
  <NextContinuationToken>1ueGcxLPRx1Tr/XYExHnhbYLgveDs2J/wm36Hy4vbOwM=</NextContinuationToken>
  <Contents><Key>Jazz/</Key><Size>0</Size></Contents>
  <Contents><Key>Jazz/10 - Dieci.flac</Key><Size>123</Size></Contents>
  <Contents><Key>Jazz/2 - Due.mp3</Key><Size>45</Size></Contents>
  <CommonPrefixes><Prefix>Jazz/Miles Davis/</Prefix></CommonPrefixes>
</ListBucketResult>""".toByteArray()

    private val page2 = """<ListBucketResult xmlns="http://s3.amazonaws.com/doc/2006-03-01/">
  <Prefix>Jazz/</Prefix><IsTruncated>false</IsTruncated>
  <Contents><Key>Jazz/cover.jpg</Key><Size>9</Size></Contents>
  <Contents><Key>Jazz/._2 - Due.mp3</Key><Size>4</Size></Contents>
  <CommonPrefixes><Prefix>Jazz/.Trash/</Prefix></CommonPrefixes>
  <CommonPrefixes><Prefix>Jazz/Chet Baker/</Prefix></CommonPrefixes>
</ListBucketResult>""".toByteArray()

    @Test
    fun parsesPageWithTokenAndIgnoresTopLevelPrefix() {
        val p = S3Client.parseListPage(page1)
        assertEquals(listOf("Jazz/Miles Davis/"), p.folders)
        assertEquals(listOf("Jazz/", "Jazz/10 - Dieci.flac", "Jazz/2 - Due.mp3"), p.files.map { it.key })
        assertEquals(123L, p.files[1].size)
        assertEquals("1ueGcxLPRx1Tr/XYExHnhbYLgveDs2J/wm36Hy4vbOwM=", p.nextToken)
        assertNull(S3Client.parseListPage(page2).nextToken)
    }

    @Test
    fun contentFiltersAndSorts() {
        val a = S3Client.parseListPage(page1)
        val b = S3Client.parseListPage(page2)
        val c = Library.content("Jazz/", Listing(a.folders + b.folders, a.files + b.files))
        assertEquals(listOf("Chet Baker", "Miles Davis"), c.folders.map { it.name })
        assertEquals(listOf("2 - Due.mp3", "10 - Dieci.flac"), c.tracks.map { it.name })
        assertEquals(1, c.otherFiles) // cover.jpg; the «Jazz/» placeholder and «._2 - Due.mp3» do not count
    }

    @Test
    fun manyItemsAcrossPages() {
        val files = (1..2500).map { RemoteFile("Album/$it - brano.mp3", 1) }
        val c = Library.content("Album/", Listing(emptyList(), files))
        assertEquals(2500, c.tracks.size)
        assertEquals("1 - brano.mp3", c.tracks.first().name)
        assertEquals("2500 - brano.mp3", c.tracks.last().name)
    }

    @Test
    fun errorCode() {
        val xml = "<Error><Code>SignatureDoesNotMatch</Code><Message>x</Message></Error>".toByteArray()
        assertEquals("SignatureDoesNotMatch", S3Client.parseErrorCode(xml))
        assertNull(S3Client.parseErrorCode(ByteArray(0)))
    }

    @Test
    fun naturalOrder() {
        val sorted = listOf("10 - b", "2 - a", "Èra", "erba", "1 - z", "02 - c", "B", "a")
            .sortedWith(NaturalOrder)
        assertEquals(listOf("1 - z", "2 - a", "02 - c", "10 - b", "a", "B", "Èra", "erba"), sorted)
    }

    @Test
    fun foldersAndTitles() {
        assertEquals("Jazz/", Library.parent("Jazz/Miles Davis/"))
        assertEquals("", Library.parent("Jazz/"))
        assertEquals("Miles Davis", Library.folderName("Jazz/Miles Davis/"))
        assertEquals("01 So What", Library.title("01 So What.flac"))
    }
}

class BucketsTest {
    @Test
    fun parsesBucketNames() {
        val xml = """<?xml version="1.0" encoding="UTF-8"?>
<ListAllMyBucketsResult xmlns="http://s3.amazonaws.com/doc/2006-03-01/">
  <Owner><ID>abc</ID><DisplayName>utente</DisplayName></Owner>
  <Buckets>
    <Bucket><Name>musica</Name><CreationDate>2026-01-01T00:00:00.000Z</CreationDate></Bucket>
    <Bucket><Name>foto</Name><CreationDate>2026-01-02T00:00:00.000Z</CreationDate></Bucket>
  </Buckets>
</ListAllMyBucketsResult>""".toByteArray()
        assertEquals(listOf("musica", "foto"), S3Client.parseBuckets(xml))
    }

}

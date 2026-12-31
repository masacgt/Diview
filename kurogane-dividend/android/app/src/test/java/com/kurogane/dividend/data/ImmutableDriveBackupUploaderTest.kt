package com.kurogane.dividend.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.time.Instant
import java.util.UUID

class ImmutableDriveBackupUploaderTest {
    private val fixedTime = Instant.parse("2027-01-01T02:03:04.567Z")
    private val firstId = UUID.fromString("11111111-2222-4333-8444-555555555555")
    private val secondId = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee")
    private val payload = byteArrayOf(0, 13, 10, 42, -1, 0, 12)
    private val expectedName = "Diview_Backup_20270101T020304567Z_${firstId}.dvm"

    private data class FakeFile(val name: String, val bytes: ByteArray)
    private data class Call(val method: String, val url: String, val maxResponseBytes: Int)

    private class FakeDrive : DriveBackupTransport {
        val files = linkedMapOf(
            "legacy-stocks" to FakeFile("stocks.dvm", byteArrayOf(1, 2)),
            "legacy-extras" to FakeFile("extras.dvm", byteArrayOf(3, 4)),
            "previous-complete" to FakeFile("Diview_Backup_previous.dvm", byteArrayOf(5, 6))
        )
        val calls = mutableListOf<Call>()
        var attempts = 0
        var omitSha256 = false
        var omitMd5 = false
        var reply: (JSONObject) -> ByteArray = { it.toString().toByteArray(Charsets.UTF_8) }
        var failAfterCreate: String? = null
        var readBack: ((ByteArray) -> ByteArray)? = null
        override fun execute(method: String, url: String, accessToken: String, body: ByteArray?,
            contentType: String?, maxResponseBytes: Int): ByteArray {
            assertEquals("fixture-token", accessToken)
            calls += Call(method, url, maxResponseBytes)
            if (method == "GET") {
                assertNull(body)
                assertNull(contentType)
                val id = url.substringAfterLast('/').substringBefore('?')
                assertTrue(id.startsWith("new-")) // verification can never read previous/legacy files
                val data = files.getValue(id).bytes
                return readBack?.invoke(data) ?: data.copyOf()
            }
            assertEquals("POST", method)
            assertEquals("https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id,name,size,sha256Checksum,md5Checksum", url)
            val boundary = requireNotNull(contentType).substringAfter("multipart/related; boundary=")
            val multipart = requireNotNull(body).toString(Charsets.ISO_8859_1)
            val metaStart = "--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n"
            val dataStart = "\r\n--$boundary\r\nContent-Type: application/octet-stream\r\n\r\n"
            assertTrue(multipart.startsWith(metaStart))
            assertTrue(multipart.endsWith("\r\n--$boundary--\r\n"))
            val metadata = JSONObject(multipart.substringAfter(metaStart).substringBefore(dataStart))
            assertEquals("application/octet-stream", metadata.getString("mimeType"))
            assertEquals("root", metadata.getJSONArray("parents").getString(0))
            assertFalse(metadata.has("id"))
            val bytes = multipart.substringAfter(dataStart).removeSuffix("\r\n--$boundary--\r\n").toByteArray(Charsets.ISO_8859_1)
            val id = "new-${++attempts}"
            val name = metadata.getString("name")
            val actual = if (failAfterCreate == "partial") bytes.copyOf(2) else bytes
            files[id] = FakeFile(name, actual)
            if (failAfterCreate != null) throw IOException("synthetic interrupted/lost response")
            val result = JSONObject().put("id", id).put("name", name).put("size", actual.size.toString())
            if (!omitSha256) result.put("sha256Checksum", ImmutableDriveBackupUploader.digest("SHA-256", actual))
            if (!omitMd5) result.put("md5Checksum", ImmutableDriveBackupUploader.digest("MD5", actual))
            return reply(result)
        }
    }

    private fun uploader(drive: FakeDrive, uuids: List<UUID> = listOf(firstId)): ImmutableDriveBackupUploader {
        val ids = uuids.iterator()
        return ImmutableDriveBackupUploader(drive, { fixedTime }, { ids.next() })
    }

    private fun assertFailure(block: () -> Unit) {
        try { block(); fail("Expected unverified upload to fail") }
        catch (_: Exception) { /* must not return verified success */ }
    }

    private fun assertPreviousUntouched(drive: FakeDrive) {
        assertArrayEquals(byteArrayOf(1, 2), drive.files.getValue("legacy-stocks").bytes)
        assertArrayEquals(byteArrayOf(3, 4), drive.files.getValue("legacy-extras").bytes)
        assertArrayEquals(byteArrayOf(5, 6), drive.files.getValue("previous-complete").bytes)
        assertTrue(drive.calls.none { it.method == "PATCH" || it.method == "DELETE" })
    }

    @Test fun verifiesMetadataAndSha256WithSingleNewPost() {
        val drive = FakeDrive()
        val receipt = uploader(drive).upload("fixture-token", payload)
        assertEquals("new-1", receipt.id)
        assertEquals(expectedName, receipt.fileName)
        assertEquals(fixedTime, receipt.createdAt)
        assertEquals(firstId.toString(), receipt.generationId)
        assertEquals(payload.size.toLong(), receipt.sizeBytes)
        assertEquals(ImmutableDriveBackupUploader.digest("SHA-256", payload), receipt.sha256)
        assertArrayEquals(payload, drive.files.getValue(receipt.id).bytes)
        assertEquals(listOf("POST"), drive.calls.map { it.method })
        assertPreviousUntouched(drive)
    }

    @Test fun absentSha256ReadsOnlyTheExactNewIdWithBoundedSize() {
        for (omitMd5 in listOf(false, true)) {
            val drive = FakeDrive().apply { omitSha256 = true; this.omitMd5 = omitMd5 }
            val receipt = uploader(drive).upload("fixture-token", payload)
            assertEquals(listOf("POST", "GET"), drive.calls.map { it.method })
            assertEquals("https://www.googleapis.com/drive/v3/files/${receipt.id}?alt=media", drive.calls.last().url)
            assertEquals(payload.size, drive.calls.last().maxResponseBytes)
            assertPreviousUntouched(drive)
        }
    }

    @Test fun incorrectIdentitySizeOrChecksumNeverReturnsVerifiedSuccess() {
        val edits: List<(JSONObject) -> JSONObject> = listOf(
            { it.put("name", "older.dvm") }, { it.put("id", "") }, { it.put("id", "../legacy-stocks") },
            { it.remove("size"); it }, { it.put("size", payload.size + 1) },
            { it.put("sha256Checksum", "0".repeat(64)) }, { it.put("sha256Checksum", "invalid") },
            { it.put("md5Checksum", "0".repeat(32)) }, { it.put("md5Checksum", "invalid") }
        )
        for (edit in edits) {
            val drive = FakeDrive().apply { reply = { edit(it).toString().toByteArray(Charsets.UTF_8) } }
            assertFailure { uploader(drive).upload("fixture-token", payload) }
            assertEquals(listOf("POST"), drive.calls.map { it.method })
            assertPreviousUntouched(drive)
        }
    }

    @Test fun malformedResponseAndMismatchedReadbackNeverReturnVerifiedSuccess() {
        val malformed = FakeDrive().apply { reply = { "{".toByteArray() } }
        assertFailure { uploader(malformed).upload("fixture-token", payload) }
        assertEquals(listOf("POST"), malformed.calls.map { it.method })
        for (tampered in listOf(payload.copyOf(2), payload.copyOf().also { it[0] = 99 }, payload + 1.toByte())) {
            val drive = FakeDrive().apply { omitSha256 = true; readBack = { tampered } }
            assertFailure { uploader(drive).upload("fixture-token", payload) }
            assertEquals(listOf("POST", "GET"), drive.calls.map { it.method })
            assertPreviousUntouched(drive)
        }
    }

    @Test fun interruptedOrLostReplyRetriesWithSeparateGenerationAndPreservesPrevious() {
        for (failure in listOf("partial", "lost-reply")) {
            val drive = FakeDrive().apply { failAfterCreate = failure }
            val uploader = uploader(drive, listOf(firstId, secondId))
            assertFailure { uploader.upload("fixture-token", payload) }
            assertEquals(listOf("POST"), drive.calls.map { it.method }) // no automatic retry/overwrite
            val first = drive.files.getValue("new-1").bytes.copyOf()
            drive.failAfterCreate = null
            val receipt = uploader.upload("fixture-token", payload)
            assertEquals("new-2", receipt.id)
            assertEquals(secondId.toString(), receipt.generationId)
            assertNotEquals(expectedName, receipt.fileName)
            assertArrayEquals(first, drive.files.getValue("new-1").bytes)
            assertArrayEquals(payload, drive.files.getValue("new-2").bytes)
            assertEquals(listOf("POST", "POST"), drive.calls.map { it.method })
            assertPreviousUntouched(drive)
        }
    }

    @Test fun duplicateNameDoesNotCauseANameLookupOrOverwrite() {
        val drive = FakeDrive().apply { files["duplicate-name"] = FakeFile(expectedName, byteArrayOf(77)) }
        val receipt = uploader(drive).upload("fixture-token", payload)
        assertEquals("new-1", receipt.id)
        assertEquals(expectedName, receipt.fileName)
        assertArrayEquals(byteArrayOf(77), drive.files.getValue("duplicate-name").bytes)
        assertArrayEquals(payload, drive.files.getValue(receipt.id).bytes)
        assertEquals(listOf("POST"), drive.calls.map { it.method })
        assertPreviousUntouched(drive)
    }

    @Test fun readbackFailureDoesNotDeleteOrAutomaticallyRetryNewFile() {
        val drive = FakeDrive().apply { omitSha256 = true; readBack = { throw IOException("synthetic") } }
        val uploader = uploader(drive, listOf(firstId, secondId))
        assertFailure { uploader.upload("fixture-token", payload) }
        assertEquals(listOf("POST", "GET"), drive.calls.map { it.method })
        drive.readBack = null
        val receipt = uploader.upload("fixture-token", payload)
        assertEquals("new-2", receipt.id)
        assertEquals(listOf("POST", "GET", "POST", "GET"), drive.calls.map { it.method })
        assertArrayEquals(payload, drive.files.getValue("new-1").bytes)
        assertPreviousUntouched(drive)
    }

    @Test fun invalidInputsAndLegacyWriterFailBeforeAnyRequest() {
        val drive = FakeDrive()
        assertFailure { uploader(drive).upload("", payload) }
        assertFailure { uploader(drive).upload("fixture-token", byteArrayOf()) }
        assertFailure { uploader(drive).upload("fixture-token", ByteArray(ImmutableDriveBackupUploader.MAX_FILE_BYTES + 1)) }
        assertTrue(drive.calls.isEmpty())
        @Suppress("DEPRECATION")
        assertFailure { GoogleDriveBackupClient.upload("fixture-token", "legacy.dvm", payload) }
    }

    @Test fun publicUploaderRejectsNonV2BeforeNetworkTransport() {
        for (bytes in listOf(byteArrayOf(), "plaintext".toByteArray(), "DVMV2".toByteArray())) {
            assertThrows(IllegalArgumentException::class.java) { GoogleDriveBackupClient.uploadGeneration("synthetic", bytes) }
        }
    }

}

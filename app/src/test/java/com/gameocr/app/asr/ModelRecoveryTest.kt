package com.gameocr.app.asr

import com.gameocr.app.update.isNewerThaiRelease
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModelRecoveryTest {
    @get:Rule val temp = TemporaryFolder()
    private val good = "model-data".toByteArray()
    private val spec = AsrModelFile("weights.onnx", good.size.toLong(),
        MessageDigest.getInstance("SHA-256").digest(good).joinToString("") { "%02x".format(it) })

    @Test fun repeatedUpgradesDoNotAllocateAnotherModel() = runBlocking {
        val root = temp.newFolder()
        val original = root.resolve("old").apply { mkdir() }.resolve(spec.name).apply { writeBytes(good) }
        val target = root.resolve("current")
        assertEquals(1, AsrModelFiles.recover(target, listOf(spec)))
        repeat(500) { assertEquals(0, AsrModelFiles.recover(target, listOf(spec))) }
        assertTrue(Files.isSameFile(original.toPath(), target.resolve(spec.name).toPath()))
        assertEquals(2, root.listFiles()!!.size)
    }

    @Test fun invalidOrUnrelatedFilesAreNeverReusedOrDeleted() = runBlocking {
        val root = temp.newFolder()
        val mismatch = root.resolve("old").apply { mkdir() }.resolve(spec.name).apply { writeBytes(ByteArray(good.size)) }
        val other = temp.newFile().apply { writeBytes(good) }
        val link = root.resolve("link").apply { mkdir() }.resolve(spec.name)
        Files.createSymbolicLink(link.toPath(), other.toPath())
        assertEquals(0, AsrModelFiles.recover(root.resolve("new"), listOf(spec)))
        assertTrue(mismatch.isFile && other.isFile && link.isFile)
        assertFalse(root.resolve("new").exists())
    }

    @Test fun importRetainsPartialFilesAndDoesNotRecopyVerifiedWeights() = runBlocking {
        val root = temp.newFolder()
        val target = root.resolve("current").apply { mkdir() }
        target.resolve(spec.name).writeBytes(good)
        target.resolve("unrelated").writeText("keep")
        val staging = root.resolve("stage")
        val source = AsrImportSource(spec.name, spec.bytes) { error("must not re-read a valid weight") }
        assertNull(AsrModelFiles.stageVerified(listOf(spec to source), staging, target))
        AsrModelFiles.installStaged(staging, target)
        val preserved = root.listFiles()!!.single { it.name.startsWith(".preserved-") }
        assertEquals("keep", preserved.resolve("unrelated").readText())
        assertTrue(Files.isSameFile(preserved.resolve(spec.name).toPath(), target.resolve(spec.name).toPath()))
    }

    @Test fun legacyIdentityAndPathsAreRestricted() {
        assertTrue(LegacyThaiModel.matches(25, true, LegacyThaiModel.CERT))
        assertFalse(LegacyThaiModel.matches(24, true, LegacyThaiModel.CERT))
        assertFalse(LegacyThaiModel.matches(25, false, LegacyThaiModel.CERT))
        assertFalse(LegacyThaiModel.matches(25, true, "other"))
        AsrModelId.entries.forEach { model ->
            model.files.forEach {
                assertTrue(LegacyThaiModel.path(model, it).matches(Regex("files/asr/[a-z0-9_]+/[0-9a-f]{40}/[A-Za-z0-9._-]+")))
            }
            assertThrows(IllegalArgumentException::class.java) { LegacyThaiModel.path(model, spec.copy(name = "../x")) }
        }
    }

    @Test fun updateOnlyWithinThaiChannel() {
        assertTrue(isNewerThaiRelease("0.4.8-thai.10", "0.4.8-thai.9"))
        assertTrue(isNewerThaiRelease("0.5.0-thai.1", "0.4.8-thai.8"))
        for (tag in listOf("0.4.8-thai.7", "0.4.8-thai.8", "0.5.0", "latest", "0.4.8-thai.9-dev")) {
            assertFalse(isNewerThaiRelease(tag, "0.4.8-thai.8"))
        }
    }
}

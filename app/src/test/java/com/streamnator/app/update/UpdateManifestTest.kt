package com.streamnator.app.update

import com.streamnator.app.update.KoofrUpdates.UpdateStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

class UpdateManifestTest {
    private val data = "signed-apk".toByteArray()
    private val digest = MessageDigest.getInstance("SHA-256").digest(data)
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun manifest(filename: String = "NovaIPTV-Android-1.0.1.apk",
                         code: String = "2", size: String = "${data.size}",
                         hash: String = digest): String =
        """{"schema":1,"android":{"version":"1.0.1","version_code":$code,"filename":"$filename","size":$size,"sha256":"$hash"}}"""

    @Test fun parsesThePublishedAndroidUpdate() {
        val artifact = UpdateManifest.parse(manifest())
        assertEquals(2L, artifact.versionCode)
        assertEquals("NovaIPTV-Android-1.0.1.apk", artifact.filename)
    }

    @Test fun rejectsUnsafeNamesAndInvalidMetadata() {
        for (invalid in listOf(
            manifest(filename = "../evil.apk"), manifest(filename = "app.exe"),
            manifest(code = "0"), manifest(code = "\"2\""), manifest(size = "true"),
            manifest(size = "524288001"), manifest(hash = "z".repeat(64)), "{}"
        )) {
            assertThrows(UpdateException::class.java) { UpdateManifest.parse(invalid) }
        }
    }

    @Test fun acceptsOnlyTheExpectedSizeAndDigest() {
        val artifact = UpdateManifest.parse(manifest())
        val output = ByteArrayOutputStream()
        UpdateStream.copy(ByteArrayInputStream(data), output, artifact)
        assertArrayEquals(data, output.toByteArray())
        assertThrows(UpdateException::class.java) {
            UpdateStream.copy(ByteArrayInputStream("bad".toByteArray()), ByteArrayOutputStream(), artifact)
        }
        assertThrows(UpdateException::class.java) {
            UpdateStream.copy(ByteArrayInputStream(data + 1), ByteArrayOutputStream(), artifact)
        }
    }

    @Test fun rejectsInsecureOrCredentialBearingUpdateAddresses() {
        for (url in listOf("http://example.test", "https://user:pass@example.test", "https://example.test/?x=1")) {
            assertThrows(UpdateException::class.java) { KoofrUpdates(url, "user", "password") }
        }
    }

    @Test fun appendsTheSameFolderWithOrWithoutATrailingSlash() {
        for (url in listOf("https://example.test/dav/Koofr", "https://example.test/dav/Koofr/")) {
            assertEquals("https://example.test/dav/Koofr/StreamNator/updates/", updateFolder(url).toString())
        }
    }
}

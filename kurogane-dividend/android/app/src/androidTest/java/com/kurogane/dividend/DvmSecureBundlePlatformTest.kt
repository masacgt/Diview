package com.kurogane.dividend

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kurogane.dividend.data.DvmSecureBundleCodec
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

@RunWith(AndroidJUnit4::class)
class DvmSecureBundlePlatformTest {
    @Test fun portableFixtureDecryptsWithAndroidProviderAndWrongPasswordFails() {
        // Independent Python hashlib PBKDF2 + .NET AES-GCM fixture; no device data.
        val file = java.util.Base64.getDecoder().decode("RFZNVjIACSfAAAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaG3kSNZnEhmqFkikk5Bckmc3rmIhh/6ebKABVuEzaeyhV9Nv6OfU5nGWVVdyXMyXgVu5Ka7F0WrGd5MXjS4PMzRhnWCv1yQ6fw4Z9pRYSEXjzudNxA9+uLu3wk9m197hpyFmvGoy8bho0i25/JmB5gT70JOhPWzs+V7zxMbUuch5t484R1NKBJCOI9D+ekKtnWZS0RSRpnan1ln9U45Ezf4Pdvsh5BPRiqUUhXJ6Tii1ltpXdb+thlBdjvtrncj6xITUGQus1mePlkWLTOBL/H8C+")
        val pass = "synthetic-日本語-🔐-case".toCharArray()
        try {
            val bundle = DvmSecureBundleCodec.parseBundle(file, pass)
            assertEquals(Instant.parse("2026-12-31T15:00:00Z"), bundle.createdAt)
            assertEquals("12345678-1111-2222-3333-123456789abc", bundle.generationId)
            assertEquals(listOf(0, 0), bundle.previews.map { it.itemCount })
            val roundTrip = DvmSecureBundleCodec.export(emptyList(), emptyMap(), emptyMap(), emptyMap(), emptyList(), emptySet(), pass)
            assertEquals(listOf(0, 0), DvmSecureBundleCodec.parse(roundTrip, pass).map { it.itemCount })
            assertThrows(IllegalArgumentException::class.java) {
                DvmSecureBundleCodec.parse(file, "wrong".toCharArray())
            }
        } finally {
            pass.fill('\u0000')
        }
    }
}

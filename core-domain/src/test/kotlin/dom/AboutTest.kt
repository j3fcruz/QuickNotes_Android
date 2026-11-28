package com.patronhubdevs.quicknotes.domain

import com.patronhubdevs.quicknotes.crypto.RuntimeInfo
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class AboutTest {
    private val root = File(System.getProperty("project.dir") ?: "..")
    private val gradle get() = File(root, "app/build.gradle.kts").readText()

    @Test fun publisherIdentityIsExact() {
        assertEquals("PatronHubDevs IT Services", Publisher.NAME)
        assertEquals("https://patronhubdevs.com", Publisher.WEBSITE_URL); assertEquals("Official Website", Publisher.WEBSITE_LABEL)
        assertTrue(SafeLinks.isSafeHttps(Publisher.WEBSITE_URL))
        assertEquals("© 2031 PatronHubDevs IT Services. All rights reserved.", Publisher.copyright(2031))
    }

    @Test fun productWebsiteOmittedUntilAssignedAndNeverAnotherProducts() {
        val u = ProductSite.url
        if (u != null) { assertTrue(SafeLinks.isSafeHttps(u)); assertFalse(listOf("videosphere", "secure-contact", "my-weather").any { u.contains(it) }) }
        assertEquals("Official Product Website", ProductSite.LABEL)
    }

    @Test fun onlyPlainHttpsLinksAreAllowed() {
        for (bad in listOf("http://patronhubdevs.com", "javascript:alert(1)", "intent://x#Intent;end", "file:///etc/passwd", "https://", "https://patronhubdevs.com@evil.example",
            "patronhubdevs.com", "", "https://a b.com")) assertFalse(bad, SafeLinks.isSafeHttps(bad))
        assertFalse(SafeLinks.isSafeHttps(null))
        assertTrue(SafeLinks.isSafeHttps("https://quicknotes.patronhubdevs.com/about"))
    }

    @Test fun changelogMatchesInstalledVersionExactly() {
        val vn = Regex("""versionName\s*=\s*"([^"]+)"""").find(gradle)!!.groupValues[1]
        val vc = Regex("""versionCode\s*=\s*(\d+)""").find(gradle)!!.groupValues[1].toInt()
        assertNotNull("app/build.gradle.kts versionName $vn has no Changelog entry", Changelog.forVersion(vn))
        assertEquals(vn, Changelog.forVersion(vn)!!.versionName); assertTrue(vc >= Changelog.entries.size)
        assertNull("a newer/unrelated release must never be shown", Changelog.forVersion("99.0.0"))
        assertNull(Changelog.forVersion("1.0")); assertNull(Changelog.forVersion(""))
    }

    @Test fun changelogIsWellFormedNewestFirstAndNotPadded() {
        val v = Changelog.entries.map { it.versionName }
        assertEquals(v.distinct(), v)
        fun key(s: String) = s.split(".").map { it.toInt() }
        for (i in 0 until v.size - 1) assertTrue("newest first", key(v[i]).zip(key(v[i + 1])).first { it.first != it.second }.let { it.first > it.second })
        Changelog.entries.forEach { e -> assertTrue(e.sections.isNotEmpty()); e.sections.forEach { (_, l) -> l.forEach { assertTrue(it.isNotBlank()) } } }
        assertTrue(Changelog.forVersion("1.0.1")!!.sections.map { it.first }.containsAll(listOf("Bug fixes", "Security", "Performance")))
    }

    @Test fun bundledLibraryVersionComesFromTheLibrary() {
        val v = RuntimeInfo.bouncyCastleVersion()
        assertTrue(v, Regex("""\d+\.\d+""").matches(v)); assertTrue(v.toDouble() >= 1.70)
    }
}

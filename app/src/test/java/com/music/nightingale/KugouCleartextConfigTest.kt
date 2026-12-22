package com.music.nightingale

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Locks the Kugou cleartext allow-list to the three hosts that really need it.
 * The old wildcard (`kugou.com includeSubdomains=true`) also downgraded
 * gateway.kugou.com and kugouvip.kugou.com, which carry tokens and signatures.
 */
class KugouCleartextConfigTest {

    private val xml: String by lazy {
        val candidates = listOf(
            File("src/main/res/xml/network_security_config.xml"),
            File("app/src/main/res/xml/network_security_config.xml"),
        )
        candidates.first { it.exists() }.readText()
    }

    @Test
    fun `only the known HTTP-only Kugou hosts are allowed in cleartext`() {
        assertTrue(xml.contains("""<domain includeSubdomains="false">login.user.kugou.com</domain>"""))
        assertTrue(xml.contains("""<domain includeSubdomains="false">fs.youthandroid.kugou.com</domain>"""))
        assertTrue(xml.contains("""<domain includeSubdomains="false">fs.youthandroid2.kugou.com</domain>"""))
    }

    @Test
    fun `the whole kugou domain is no longer whitelisted`() {
        assertFalse(xml.contains(">kugou.com<"))
        assertFalse(Regex("""<domain[^>]*includeSubdomains="true"[^>]*>\s*([a-z0-9.-]*\.)?kugou\.com\s*</domain>""")
            .containsMatchIn(xml))
    }

    @Test
    fun `token-carrying Kugou API hosts stay HTTPS-only`() {
        val guarded = listOf(
            "gateway.kugou.com",
            "login-user.kugou.com",
            "kugouvip.kugou.com",
            "www.kugou.com",
            "imge.kugou.com",
            "imgessl.kugou.com",
        )
        guarded.forEach { host ->
            assertFalse("$host must not be on the cleartext allow-list", xml.contains(">$host<"))
        }
    }
}

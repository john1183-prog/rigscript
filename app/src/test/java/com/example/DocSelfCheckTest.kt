package com.example

import com.example.engine.doc.DocCodec
import com.example.engine.doc.DocDecodeException
import com.example.engine.doc.DocSelfCheck
import com.example.engine.doc.DocState
import com.example.engine.doc.J
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** V3 L1.5: the Self-test's document group, run on the JVM with the app's codec; on the phone it runs on the installed build. */
class DocSelfCheckTest {
    @Test
    fun theDocumentGroupPassesWithTheAppsCodec() {
        val r = DocSelfCheck.run(Fixtures.docCodec())
        assertTrue(r.summary, r.ok)
        assertTrue("93 settings and the text, patch and history checks: ${r.total}", r.total >= 100)
        assertTrue(r.summary, r.summary.startsWith("DOCUMENT GROUP: all ${r.total} checks passed"))
    }

    @Test
    fun aBrokenCodecIsReportedByNameAndNeverThrows() {
        val broken = object : DocCodec {
            override fun encode(state: DocState, section: String, lean: Boolean): J = throw DocDecodeException("broken on purpose")
            override fun decode(state: DocState, section: String, tree: J): DocState = throw DocDecodeException("broken on purpose")
        }
        val r = DocSelfCheck.run(broken)
        assertFalse(r.ok)
        assertTrue(r.summary, r.summary.startsWith("DOCUMENT GROUP: ") && r.summary.contains("FAILED"))
        assertTrue(r.failures.size >= 10)
    }
}

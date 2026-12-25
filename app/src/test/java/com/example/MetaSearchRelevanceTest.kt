package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MetaSearchRelevanceTest {

    private lateinit var engine: MetaSearchEngine

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        engine = MetaSearchEngine(ProxyManager(context))
    }

    @Test
    fun `analyzeQuery isolates mandatory core subject from modifiers and stop words`() {
        val freeFire = MetaSearchEngine.analyzeQuery("free fire hack apk")
        assertEquals(listOf("free", "fire"), freeFire.mandatoryCoreTerms)
        assertEquals(listOf("hack", "apk"), freeFire.modifierTerms)

        val physics = MetaSearchEngine.analyzeQuery("the class 10 physics chapter 3 pdf")
        assertEquals(listOf("class", "10", "physics", "chapter", "3"), physics.mandatoryCoreTerms)
        assertEquals(listOf("pdf"), physics.modifierTerms)
    }

    @Test
    fun `buildEffectiveQuery quotes core subject phrase for upstream engines`() {
        val boostedFreeFire = engine.buildEffectiveQuery("free fire hack apk", SearchCategory.ALL)
        assertTrue(boostedFreeFire.startsWith("\"free fire\""))
        assertTrue(boostedFreeFire.contains("hack"))
        assertTrue(boostedFreeFire.contains("apk"))

        val boostedPhysicsPdf = engine.buildEffectiveQuery("class 10 physics chapter 3", SearchCategory.PDF)
        assertTrue(boostedPhysicsPdf.contains("\"class 10\""))
        assertTrue(boostedPhysicsPdf.contains("filetype:pdf"))
    }

    @Test
    fun `drops unrelated generic hack apk results missing core subject free fire`() {
        val candidates = listOf(
            result("PUBG Mobile Hack APK Download Latest", "https://example.com/pubg-hack-apk", "Download PUBG hack apk"),
            result("Amazon Fire TV Mod APK", "https://example.com/fire-tv-mod-apk", "Fire stick mod apk"),
            result("Generic Android APK Hacks", "https://example.com/android-hack-apk", "Best hack apk tools"),
            result("Free Fire Hack APK Guide", "https://example.com/free-fire-hack-apk", "Complete Free Fire hack apk info"),
        )

        val filtered = engine.scoreAndFilterByRelevance(
            items = candidates,
            rawQuery = "free fire hack apk",
            category = SearchCategory.ALL,
        )

        assertEquals(1, filtered.size)
        assertEquals("Free Fire Hack APK Guide", filtered.first().title)
    }

    @Test
    fun `ranks Tier 1 exact phrase ahead of Tier 2 title-url ahead of Tier 3 snippet`() {
        val candidates = listOf(
            // Tier 3: "pdf" and "3" only appear in snippet
            result(
                title = "Class 10 Physics Notes",
                url = "https://notes.example.org/class-10-physics",
                snippet = "Covers chapter 3 electricity and magnetism pdf download",
            ),
            // Tier 2: all words in title + url, not exact contiguous phrase
            result(
                title = "NCERT Physics Solutions Class 10 (Chapter 3)",
                url = "https://edu.example.org/physics-pdf",
                snippet = "Full textbook answers",
            ),
            // Tier 1: exact full phrase in title
            result(
                title = "Class 10 Physics Chapter 3 PDF Notes",
                url = "https://books.example.org/ncert",
                snippet = "Download chapter notes",
            ),
        )

        val ranked = engine.scoreAndFilterByRelevance(
            items = candidates,
            rawQuery = "class 10 physics chapter 3 pdf",
            category = SearchCategory.ALL,
        )

        assertEquals(3, ranked.size)
        assertEquals("Class 10 Physics Chapter 3 PDF Notes", ranked[0].title)
        assertEquals("NCERT Physics Solutions Class 10 (Chapter 3)", ranked[1].title)
        assertEquals("Class 10 Physics Notes", ranked[2].title)
    }

    @Test
    fun `gentle fallback below 5 strict results still strictly enforces Rule A core subject`() {
        val candidates = listOf(
            // Passes Rule A + Rule B (Tier 1)
            result("Free Fire Hack APK Download", "https://example.com/free-fire-hack-apk", "Free Fire hack apk"),
            // Passes Rule A only (missing both hack and apk -> 50% < 75%)
            result("Free Fire Official Wiki", "https://example.com/free-fire", "Garena Free Fire characters and maps"),
            // Fails Rule A (has hack + apk, missing free fire) -> MUST NEVER APPEAR
            result("Clash of Clans Hack APK", "https://example.com/coc-hack-apk", "Unlimited gems hack apk"),
        )

        val results = engine.scoreAndFilterByRelevance(
            items = candidates,
            rawQuery = "free fire hack apk",
            category = SearchCategory.ALL,
        )

        assertEquals(2, results.size)
        assertEquals("Free Fire Hack APK Download", results[0].title)
        assertEquals("Free Fire Official Wiki", results[1].title)
        assertFalse(results.any { it.title.contains("Clash of Clans") })
    }

    @Test
    fun `short numeric token 3 does not falsely match 2023`() {
        val candidates = listOf(
            result(
                title = "Class 10 Physics 2023 Syllabus PDF",
                url = "https://example.org/class-10-physics-chapter-2023.pdf",
                snippet = "Updated syllabus for chapter 2",
            ),
            result(
                title = "Class 10 Physics Chapter 3 PDF",
                url = "https://example.org/class-10-physics-chapter-3.pdf",
                snippet = "Chapter 3 notes",
            ),
        )

        val results = engine.scoreAndFilterByRelevance(
            items = candidates,
            rawQuery = "class 10 physics chapter 3 pdf",
            category = SearchCategory.PDF,
        )

        assertEquals(1, results.size)
        assertEquals("Class 10 Physics Chapter 3 PDF", results.first().title)
    }

    @Test
    fun `tor category resolves cleanly and renders DDG privacy favicons with globe fallback`() {
        assertEquals(SearchCategory.TOR, SearchCategory.fromTag("tor"))
        val html = engine.renderResultCardsHtml(
            results = listOf(
                result(
                    title = "Tor Project | Anonymity Online",
                    url = "https://www.torproject.org/download/",
                    snippet = "Defend yourself against tracking and surveillance.",
                ),
            ),
            category = SearchCategory.TOR,
        )
        assertTrue(html.contains("https://icons.duckduckgo.com/ip3/www.torproject.org.ico"))
        assertTrue(html.contains("fav-globe"))
        assertTrue(html.contains("loading=\"lazy\""))
    }

    @Test
    fun `script guard blocks external scripts miners executables and exempts DDG favicons`() {
        assertTrue(AdBlockEngine.isCryptoMiner("https://coinhive.com/lib/coinhive.min.js"))
        assertTrue(AdBlockEngine.isSuspiciousScriptOrExecutable("https://cdn.example.com/app.js"))
        assertTrue(AdBlockEngine.isSuspiciousScriptOrExecutable("https://cdn.example.com/payload.wasm"))
        assertTrue(AdBlockEngine.isSuspiciousScriptOrExecutable("https://dl.example.com/installer.exe"))
        assertTrue(
            AdBlockEngine.isSuspiciousScriptOrExecutable(
                url = "https://example.com/api/dynamic",
                secFetchDest = "script",
            ),
        )
        assertFalse(AdBlockEngine.isSuspiciousScriptOrExecutable("https://icons.duckduckgo.com/ip3/example.com.ico"))
        assertFalse(AdBlockEngine.isSuspiciousScriptOrExecutable("https://cinder.local/search?q=test"))
        assertFalse(
            AdBlockEngine.isSuspiciousScriptOrExecutable(
                url = "https://en.wikipedia.org/wiki/Tor_(network)",
                secFetchDest = "document",
                acceptHeader = "text/html",
            ),
        )
    }

    private fun result(title: String, url: String, snippet: String): MetaSearchResult {
        return MetaSearchResult(
            title = title,
            url = url,
            displayDomain = url,
            snippet = snippet,
            sources = listOf("DDG"),
        )
    }
}

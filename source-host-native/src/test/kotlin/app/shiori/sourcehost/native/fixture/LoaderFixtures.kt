package app.shiori.sourcehost.native.fixture

import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceFactory

/**
 * Test-only extension stand-ins for `ExtensionLoaderTest` (T51).
 *
 * They are loaded by the loader out of a jar built at test time from these very `.class` files
 * (see `ExtensionLoaderTest.writeJar`), so the loader's discovery rules are exercised against the
 * same bytecode a real extension would carry — no mocks, no production hooks.
 */

/**
 * `CatalogueSource` with only an `(String)` constructor: the shape of a factory-created source
 * (e.g. Komga's `Komga(long)`), i.e. one that must **not** be reported as a failure as long as a
 * factory or entry class produces sources.
 */
class IdOnlySource(private val label: String) : CatalogueSource {
    override val id: Long = label.hashCode().toLong()
    override val name: String = "Fixture $label"
    override val lang: String = "en"
    override val supportsLatest: Boolean = false
}

/** The `SourceFactory` entry point most Tachiyomi extensions ship. */
class FixtureFactory : SourceFactory {
    override fun createSources(): List<Source> = listOf(IdOnlySource("one"), IdOnlySource("two"))
}

/** A class that is neither a `CatalogueSource` nor a `SourceFactory` (a "library" jar entry). */
class PlainFixture

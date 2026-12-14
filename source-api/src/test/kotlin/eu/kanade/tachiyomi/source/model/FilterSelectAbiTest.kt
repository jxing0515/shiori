package eu.kanade.tachiyomi.source.model

import java.lang.reflect.Modifier
import kotlin.jvm.internal.DefaultConstructorMarker
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * T50/H4: `Filter.Select` is deliberately concrete in Shiori (upstream: `abstract`).
 *
 * This is the executable form of the ABI change:
 *  - the direct instantiation below only *compiles* while the class is concrete;
 *  - the reflective call mirrors the exact constructor descriptor the Komga 1.6.76 extension
 *    uses (`new Filter$Select` + Kotlin's synthetic default-args constructor);
 *  - the subclass test is the "existing extensions keep working" side of the compatibility claim.
 */
class FilterSelectAbiTest {

    @Test
    fun `select is concrete and directly instantiable`() {
        assertFalse(
            Modifier.isAbstract(Filter.Select::class.java.modifiers),
            "Filter.Select must stay concrete (T50 H4)",
        )

        val filter = Filter.Select("status", arrayOf("all", "ongoing"))
        assertEquals("status", filter.name)
        assertEquals(listOf("all", "ongoing"), filter.values.toList())
        assertEquals(0, filter.state)
    }

    @Test
    fun `synthetic default-args constructor matches the extension bytecode`() {
        // Komga 1.6.76 calls:
        // invokespecial Filter$Select.<init>(String,Object[],int,int,DefaultConstructorMarker)
        val ctor = Filter.Select::class.java.getDeclaredConstructor(
            String::class.java,
            Array<Any>::class.java,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            DefaultConstructorMarker::class.java,
        )
        assertTrue(ctor.isSynthetic, "Kotlin default-args constructor must stay synthetic")

        val filter = ctor.newInstance("Search for", arrayOf("Series", "Read lists", "Books"), 0, 4, null)
        filter as Filter.Select<*>
        assertEquals("Search for", filter.name)
        assertEquals(listOf("Series", "Read lists", "Books"), filter.values.toList())
        assertEquals(0, filter.state)
    }

    @Test
    fun `subclasses compiled against the abstract form keep linking`() {
        val filter = TypeSelect()
        assertEquals("Search for", filter.name)
        assertEquals(listOf("Series", "Read lists", "Books"), filter.values.toList())
        assertEquals(0, filter.state)

        // The public constructor every extension subclass calls through `: Filter.Select(...)`.
        val direct = Filter.Select::class.java.getConstructor(
            String::class.java,
            Array<Any>::class.java,
            Int::class.javaPrimitiveType,
        )
        assertFalse(direct.isSynthetic)
        assertInstanceOf(Filter::class.java, filter)
    }

    private class TypeSelect :
        Filter.Select<String>("Search for", arrayOf("Series", "Read lists", "Books"))
}

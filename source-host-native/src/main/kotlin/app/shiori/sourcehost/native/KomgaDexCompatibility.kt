package app.shiori.sourcehost.native

import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes.*
import org.objectweb.asm.Type
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.TypeInsnNode
import org.objectweb.asm.tree.VarInsnNode
import java.net.URLClassLoader
import java.nio.file.Path
import java.security.CodeSigner
import java.security.CodeSource
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarFile

/**
 * dex2jar 2.4 translates `new-instance Child; invoke-direct Parent.<init>` as `new Parent()`.
 * R8 used this valid DEX form throughout Komga 1.6.76. A preconverted jar no longer contains
 * the original allocation types, so never infer them from a filename, a field or a JVM error.
 * The small table below is transcribed from this release's original DEX (see T67).
 *
 * Both old installations and new APK conversions use this loader. Only unsigned jars with the
 * measured class ABI AND expected instructions qualify. All edits are in memory, before normal
 * JVM verification; other versions, signed jars and the user's installed file are untouched.
 */
internal object KomgaDexCompatibility {
    private const val KOMGA = "eu/kanade/tachiyomi/extension/all/komga/Komga"
    private const val OBJECT = "java/lang/Object"
    private const val SELECT = "eu/kanade/tachiyomi/source/model/Filter\$Select"
    private const val ABI = "2467e7790517454343c776037e59862033aea48100518263ff4523913972c328"

    // declaring <clinit> : DEX new-instance type for Object.<init>() allocations.
    private val singletons = ("a3:z2 b3:b3 d3:c3 d:d e3:e3 f0:f0 f2:f2 f:e g3:f3 h0:g0 h2:g2 " +
        "h3:h3 i:i j1:j1 j2:j2 j3:i3 k0:k0 k:j l1:k1 l2:k2 m0:l0 m3:c m:m o:n q:q " +
        "r0:r0 r2:q2 s2:s2 s:r t:t u2:t2 v:u w:w x2:w2 x:x y2:y2 y:y").split(' ')

    fun loader(path: Path, parent: ClassLoader): URLClassLoader {
        val location = path.toUri().toURL()
        val replacements = JarFile(path.toFile()).use(::replacements)
        if (replacements.isEmpty()) return URLClassLoader(arrayOf(location), parent)
        return object : URLClassLoader(arrayOf(location), parent) {
            private val origin = CodeSource(location, null as Array<CodeSigner>?)
            override fun findClass(name: String): Class<*> {
                val bytes = replacements[name.replace('.', '/')] ?: return super.findClass(name)
                return defineClass(name, bytes, 0, bytes.size, origin)
            }
        }
    }

    private fun replacements(jar: JarFile): Map<String, ByteArray> {
        if (jar.getJarEntry("$KOMGA.class") == null) return emptyMap()
        val entries = jar.entries().asSequence().toList()
        if (entries.any { it.name.startsWith("META-INF/", true) &&
                (it.name.substringAfterLast('.').uppercase() in setOf("SF", "RSA", "DSA", "EC") ||
                    it.name.startsWith("META-INF/SIG-", true)) }) return emptyMap()
        val manifest = jar.manifest
        if (manifest?.mainAttributes?.getValue("Sealed").equals("true", true) ||
            manifest?.entries?.values?.any { it.getValue("Sealed").equals("true", true) } == true) return emptyMap()
        val files = entries.filter { it.name.endsWith(".class") }
        if (files.size != 125 || files.any { it.size !in 1..524288L } || files.sumOf { it.size } > 4_194_304L) {
            return emptyMap()
        }
        val classes = files.associate { entry ->
            val node = ClassNode()
            jar.getInputStream(entry).use { ClassReader(it).accept(node, 0) }
            node.name to node
        }
        // Pool indexes, labels, line tables and zip order vary with each dex2jar run. Member
        // descriptors and hierarchy do not. A corrected conversion already has a different ABI.
        val rows = classes.values.flatMap { n -> buildList {
            add("${n.name}|${n.superName}|${n.interfaces.joinToString(",")}")
            n.methods.forEach { add("${n.name} M ${it.name}${it.desc}") }
            n.fields.forEach { add("${n.name} F ${it.name}:${it.desc}") }
        } }.sorted().joinToString("\n")
        if (HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(rows.toByteArray())) != ABI) {
            return emptyMap()
        }
        return try {
            val result = repair(classes).toMutableMap()
            // Preconverted b0 merges w/x/y into Object instead of r3. Fresh dex2jar 2.4
            // output (class version 52) also omits *all* StackMapTables: even f1.getFilterList
            // fails before the installer can commit it. Supply the real hierarchy to ASM.
            URLClassLoader(arrayOf(Path.of(jar.name).toUri().toURL()), javaClass.classLoader).use { types ->
                for (node in classes.values) {
                    if (node.name != "b0" && node.methods.none(::missingBranchFrames)) continue
                    val writer = object : ClassWriter(COMPUTE_FRAMES) {
                        override fun getClassLoader(): ClassLoader = types
                    }
                    node.accept(writer)
                    result[node.name] = writer.toByteArray()
                }
            }
            result
        } catch (_: IllegalArgumentException) {
            // The ABI matches but the translated instructions do not. Don't partially adapt it.
            emptyMap()
        }
    }

    private fun missingBranchFrames(method: MethodNode): Boolean {
        var needsFrame = !method.tryCatchBlocks.isNullOrEmpty()
        for (insn in method.instructions) {
            when (insn.type) {
                org.objectweb.asm.tree.AbstractInsnNode.FRAME -> return false
                org.objectweb.asm.tree.AbstractInsnNode.JUMP_INSN,
                org.objectweb.asm.tree.AbstractInsnNode.LOOKUPSWITCH_INSN,
                org.objectweb.asm.tree.AbstractInsnNode.TABLESWITCH_INSN -> needsFrame = true
            }
        }
        return needsFrame
    }

    private fun repair(classes: Map<String, ClassNode>): Map<String, ByteArray> {
        val changed = mutableSetOf<ClassNode>()
        fun constructor(type: ClassNode, desc: String) {
            require(type.methods.none { it.name == "<init>" && it.desc == desc })
            val ctor = MethodNode(ACC_PUBLIC or ACC_SYNTHETIC, "<init>", desc, null, null)
            ctor.visitVarInsn(ALOAD, 0)
            var slot = 1
            for (arg in Type.getArgumentTypes(desc)) {
                ctor.visitVarInsn(arg.getOpcode(ILOAD), slot)
                slot += arg.size
            }
            ctor.visitMethodInsn(INVOKESPECIAL, type.superName, "<init>", desc, false)
            ctor.visitInsn(RETURN)
            ctor.visitMaxs(slot, slot)
            ctor.visitEnd()
            type.methods.add(ctor)
            changed.add(type)
        }
        fun allocation(owner: String, method: String, old: String, actual: String, desc: String, count: Int = 1) {
            val from = classes.getValue(owner)
            val body = requireNotNull(from.methods.singleOrNull { it.name == method })
            val insns = body.instructions.toArray()
            val news = insns.filterIsInstance<TypeInsnNode>().filter { it.opcode == NEW && it.desc == old }
            val calls = insns.filterIsInstance<MethodInsnNode>().filter {
                it.opcode == INVOKESPECIAL && it.owner == old && it.name == "<init>" && it.desc == desc
            }
            require(news.size == count && calls.size == count)
            val target = classes.getValue(actual)
            require(target.superName == old || (target.superName == "r3" && old == OBJECT)) {
                "$owner.$method: unexpected superclass for $actual"
            }
            constructor(target, desc)
            news.forEach { it.desc = actual }
            calls.forEach { it.owner = actual }
            changed.add(from)
        }
        // r3's Object constructor was inlined into its DEX children. JVM constructors must
        // invoke their immediate superclass. Singleton children get their ctor from the table.
        val base = classes.getValue("r3")
        require(base.superName == OBJECT)
        constructor(base, "()V")
        for (name in listOf("a", "b")) {
            val type = classes.getValue(name)
            require(type.superName == base.name)
            val insns = requireNotNull(type.methods.singleOrNull { it.name == "<init>" }).instructions.toArray()
            val call = requireNotNull(insns.filterIsInstance<MethodInsnNode>().singleOrNull {
                it.opcode == INVOKESPECIAL && it.owner == OBJECT && it.name == "<init>" && it.desc == "()V" &&
                    (it.previous as? VarInsnNode)?.let { v -> v.opcode == ALOAD && v.`var` == 0 } == true
            })
            call.owner = base.name
            changed.add(type)
        }
        for (pair in singletons) {
            allocation(pair.substringBefore(':'), "<clinit>", OBJECT, pair.substringAfter(':'), "()V")
        }
        allocation("s0", "<clinit>", "java/lang/Enum", "s0", "(Ljava/lang/String;I)V", count = 5)
        allocation(KOMGA, "i", OBJECT, "s1", "()V") // chapter comparator
        allocation(KOMGA, "d", SELECT, "s3", "(Ljava/lang/String;[Ljava/lang/Object;IILkotlin/jvm/internal/DefaultConstructorMarker;)V")
        allocation(KOMGA, "d", "m2", "i2", "(Ljava/lang/String;Ljava/util/ArrayList;ZLkotlin/jvm/functions/Function1;)V")
        // No control flow or stack heights change; keep the converter's original stack maps.
        return changed.associate { node ->
            val writer = ClassWriter(0)
            node.accept(writer)
            node.name to writer.toByteArray()
        }
    }
}

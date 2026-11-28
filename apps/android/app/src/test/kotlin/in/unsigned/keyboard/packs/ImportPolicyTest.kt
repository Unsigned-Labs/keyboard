package `in`.unsigned.keyboard.packs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ImportPolicyTest {
    private val before = "before".toByteArray()
    private val after = "after".toByteArray()

    @Test fun changedStableVersionsRequireConfirmationForEveryKind() {
        val installed = listOf("keyboard_layout", "transliteration", "input_method", "dictionary")
            .associateWith { PackInfo(it, it, "1.0.0", it, null, false) }
        val incoming = installed.values.map { IncomingPack(it.id, it.kind, it.version, after) }
        val plan = describeImportPlan(2, false, incoming, emptyList(), installed, installed,
            { before }, String::compareTo, ByteArray::contentEquals)
        assertEquals(installed.keys, plan.replacements.map { it.id }.toSet())
        assertThrows(IllegalArgumentException::class.java) { plan.requireApproval(2, false) }
        plan.requireApproval(2, true)
        assertThrows(IllegalStateException::class.java) { plan.requireApproval(3, true) }
    }

    @Test fun noOpsDoNotWarnOrBecomeNewImports() {
        val pack = PackInfo("factory.layout", "keyboard_layout", "1.0.0", "Layout", null, false)
        val installed = mapOf(pack.id to pack)
        val incoming = IncomingPack(pack.id, pack.kind, pack.version, before.copyOf())
        val plan = describeImportPlan(2, true, listOf(incoming), listOf("warning"), installed, installed,
            { before }, String::compareTo, ByteArray::contentEquals)
        assertEquals(emptyList<PackInfo>(), plan.replacements)
        assertEquals(emptyList<IncomingPack>(), plan.changed)
        assertEquals(emptyList<String>(), plan.warnings)
        plan.requireApproval(2, false)
    }

    @Test fun factoryEntriesCountAgainstBothCombinedLimits() {
        val bytes = PackBudget().also { it.add(MAX_PACK_FILE_BYTES.toLong()); it.add(5L * 1024 * 1024) }
        assertThrows(IllegalArgumentException::class.java) { bytes.add(4L * 1024 * 1024) }
        val count = PackBudget().also { repeat(MAX_STAGED_PACK_COUNT) { _ -> it.add(1) } }
        assertThrows(IllegalArgumentException::class.java) { count.add(1) }
    }
}
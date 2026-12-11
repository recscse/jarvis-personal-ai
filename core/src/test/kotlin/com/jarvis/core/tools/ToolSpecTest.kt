package com.jarvis.core.tools

import com.jarvis.core.domain.CapabilityId
import com.jarvis.core.domain.CapabilityManifest
import com.jarvis.core.domain.CapabilityRisk
import com.jarvis.core.domain.SideEffectClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ToolSpecTest {
    private fun manifest(
        allowed: Set<String> = emptySet(), required: Set<String> = emptySet(), approval: Boolean = false, id: String = "test.tool"
    ) = CapabilityManifest(
        id = CapabilityId(id), version = 1, description = "test", risk = CapabilityRisk.PUBLIC_READ,
        sideEffectClass = SideEffectClass.NONE, requiresApproval = approval,
        allowedArgumentNames = allowed, requiredArgumentNames = required
    )

    private fun spec(
        manifest: CapabilityManifest = manifest(),
        modelName: String = "get_thing",
        args: List<ArgSpec> = emptyList(),
        lockTier: LockTier = LockTier.HARMLESS,
        replies: Map<String, String> = mapOf("ok" to "Done.")
    ) = ToolSpec(manifest, ToolDomain.PHONE_INFO, modelName, "A test tool.", args, lockTier, "It worked.", emptySet(), replies)

    @Test
    fun `the v1 catalogue satisfies every invariant and matches the spec`() {
        val registry = JarvisToolCatalog.v1()
        assertEquals(
            listOf("get_battery", "get_date", "get_network", "get_next_alarm", "get_storage", "get_time", "get_today_events",
                "open_app", "open_settings", "set_alarm", "set_timer", "torch"),
            registry.specs.map { it.modelName }
        )
        assertEquals(7, registry.forDomain(ToolDomain.PHONE_INFO).size)
        assertEquals(5, registry.forDomain(ToolDomain.PHONE_CONTROL).size)
        assertEquals(LockTier.PERSONAL, registry.find("get_today_events")!!.lockTier)
        assertTrue(registry.specs.all { !it.manifest.requiresApproval }, "v1 has no consequential tools")
        val capabilityRegistry = registry.asCapabilityRegistry()
        registry.specs.forEach { assertEquals(it.manifest, capabilityRegistry.find(it.manifest.id)) }
        assertNull(capabilityRegistry.find(CapabilityId("unknown")))
    }

    @Test
    fun `every clarify template refers to a required argument`() {
        JarvisToolCatalog.v1().specs.forEach { spec ->
            spec.replyTemplates.keys.filter { it.startsWith("clarify_") }.forEach { key ->
                val arg = assertNotNull(spec.arg(key.removePrefix("clarify_")), "${spec.modelName}.$key")
                assertTrue(arg.required, "${spec.modelName}.$key must name a required argument")
            }
        }
    }

    @Test
    fun `manifest arguments must match declared args`() {
        val time = ArgSpec("time", ArgType.TIME_OF_DAY, required = true, description = "time")
        assertFailsWith<IllegalArgumentException> { spec(manifest = manifest(), args = listOf(time)) }
        assertFailsWith<IllegalArgumentException> { spec(manifest = manifest(allowed = setOf("time")), args = listOf(time)) }
        spec(manifest = manifest(allowed = setOf("time"), required = setOf("time")), args = listOf(time))
    }

    @Test
    fun `consequential tools must require approval`() {
        assertFailsWith<IllegalArgumentException> { spec(lockTier = LockTier.CONSEQUENTIAL) }
        spec(manifest = manifest(approval = true), lockTier = LockTier.CONSEQUENTIAL)
    }

    @Test
    fun `names, replies and duplicates are validated`() {
        assertFailsWith<IllegalArgumentException> { spec(modelName = "Get-Thing") }
        assertFailsWith<IllegalArgumentException> { spec(modelName = "ab") }
        assertFailsWith<IllegalArgumentException> { spec(replies = mapOf("failed" to "No.")) }
        assertFailsWith<IllegalArgumentException> { spec(replies = mapOf("ok" to " ")) }
        assertFailsWith<IllegalArgumentException> { ToolRegistry(listOf(spec(), spec(manifest = manifest(id = "other")))) }
        assertFailsWith<IllegalArgumentException> { ToolRegistry(listOf(spec(), spec(modelName = "get_other"))) }
    }

    @Test
    fun `argument specs are validated`() {
        assertFailsWith<IllegalArgumentException> { ArgSpec("Day", ArgType.STRING, true, "d") }
        assertFailsWith<IllegalArgumentException> { ArgSpec("day", ArgType.ENUM, true, "d") }
        assertFailsWith<IllegalArgumentException> { ArgSpec("day", ArgType.ENUM, true, "d", enumValues = listOf("a", "a")) }
        assertFailsWith<IllegalArgumentException> { ArgSpec("day", ArgType.STRING, true, "d", enumValues = listOf("a")) }
        assertFailsWith<IllegalArgumentException> { ArgSpec("n", ArgType.INT, true, "n", minInt = 5, maxInt = 1) }
        assertFailsWith<IllegalArgumentException> { ArgSpec("n", ArgType.STRING, true, "n", minInt = 1) }
        assertFailsWith<IllegalArgumentException> { ArgSpec("n", ArgType.STRING, true, " ") }
    }
}

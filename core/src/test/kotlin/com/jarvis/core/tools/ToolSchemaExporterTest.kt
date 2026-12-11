package com.jarvis.core.tools

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ToolSchemaExporterTest {
    private val exporter = ToolSchemaExporter()

    @Test
    fun `export matches the committed golden schema`() {
        val golden = javaClass.getResourceAsStream("/tool-schema/jarvis-tools-v1.json")!!
            .readBytes().toString(Charsets.UTF_8).replace("\r\n", "\n")
        assertEquals(
            golden, exporter.export(JarvisToolCatalog.v1()),
            "The tool schema changed. If intended, run ./gradlew :core:exportToolSchema and copy " +
                "core/build/tool-schema/jarvis-tools-v1.json to core/src/test/resources/tool-schema/, " +
                "then retrain or re-evaluate models trained on the old tools_hash."
        )
    }

    @Test
    fun `export is deterministic and independent of declaration order`() {
        val registry = JarvisToolCatalog.v1()
        val reversed = ToolRegistry(registry.specs.reversed())
        assertEquals(exporter.export(registry), exporter.export(reversed))
        assertEquals(exporter.toolsHash(registry), exporter.toolsHash(reversed))
        assertTrue(exporter.export(registry).contains("\"tools_hash\": \"${exporter.toolsHash(registry)}\""))
    }

    @Test
    fun `tools hash changes when a tool contract changes`() {
        val registry = JarvisToolCatalog.v1()
        val withoutTorch = registry.only(registry.specs.map { it.modelName }.toSet() - "torch")
        assertNotEquals(exporter.toolsHash(registry), exporter.toolsHash(withoutTorch))
        val renamedDescription = ToolRegistry(registry.specs.map {
            if (it.modelName == "get_time") it.copy(modelDescription = "Local time.") else it
        })
        assertNotEquals(exporter.toolsHash(registry), exporter.toolsHash(renamedDescription))
    }

    @Test
    fun `export never contains reply templates, permissions or postconditions`() {
        val text = exporter.export(JarvisToolCatalog.v1())
        assertFalse(text.contains("Battery is at"))
        assertFalse(text.contains("READ_CALENDAR"))
        assertFalse(text.contains("was read from"))
    }
}

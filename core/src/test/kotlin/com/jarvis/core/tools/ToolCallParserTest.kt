package com.jarvis.core.tools

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ToolCallParserTest {
    private val parser = ToolCallParser(JarvisToolCatalog.v1())

    private fun accepted(text: String): ToolCall = assertIs<ToolCallParseResult.Accepted>(parser.parse(text), text).call

    private fun rejected(text: String): ToolCallRejection =
        assertIs<ToolCallParseResult.Rejected>(parser.parse(text), text).reason

    @Test
    fun `valid tool calls are accepted with normalised arguments`() {
        val alarm = assertIs<ToolCall.Invoke>(accepted("""{"tool":"set_alarm","args":{"time":"6:05","label":"gym"}}"""))
        assertEquals("set_alarm", alarm.spec.modelName)
        assertEquals(mapOf("time" to "06:05", "label" to "gym"), alarm.arguments)

        val battery = assertIs<ToolCall.Invoke>(accepted("""{"tool":"get_battery","args":{}}"""))
        assertEquals(emptyMap(), battery.arguments)
        assertIs<ToolCall.Invoke>(accepted("""{"tool":"get_time"}"""))
        assertIs<ToolCall.Invoke>(accepted(""" { "tool" : "get_today_events" , "args" : { "day" : "tomorrow" } } """))
    }

    @Test
    fun `json numbers and booleans are accepted for typed arguments`() {
        val timer = assertIs<ToolCall.Invoke>(accepted("""{"tool":"set_timer","args":{"seconds":300}}"""))
        assertEquals(mapOf("seconds" to "300"), timer.arguments)
        val torch = assertIs<ToolCall.Invoke>(accepted("""{"tool":"torch","args":{"on":true}}"""))
        assertEquals(mapOf("on" to "true"), torch.arguments)
        assertIs<ToolCall.Invoke>(accepted("""{"tool":"torch","args":{"on":"false"}}"""))
    }

    @Test
    fun `route and clarify forms are accepted`() {
        assertEquals(ToolCall.RouteToConversation, accepted("""{"route":"qwen"}"""))
        val clarify = assertIs<ToolCall.Clarify>(accepted("""{"tool":"set_alarm","clarify":"time"}"""))
        assertEquals("time", clarify.missingArgument)
    }

    @Test
    fun `unicode app names survive escaping`() {
        val call = assertIs<ToolCall.Invoke>(accepted("""{"tool":"open_app","args":{"app":"व्हाट्सएप"}}"""))
        assertEquals("व्हाट्सएप", call.arguments["app"])
        val escaped = assertIs<ToolCall.Invoke>(accepted("""{"tool":"open_app","args":{"app":"WhatsApp"}}"""))
        assertEquals("WhatsApp", escaped.arguments["app"])
    }

    @Test
    fun `malformed json is rejected`() {
        listOf(
            """{"tool":"get_time"""",
            """{"tool":"get_time"} trailing""",
            """{'tool':'get_time'}""",
            """{"tool":"get_time",}""",
            """{"tool":"get_time","tool":"get_battery"}""",
            """{"tool":"set_timer","args":{"seconds":3.5}}""",
            """{"tool":"set_timer","args":{"seconds":1e3}}""",
            """{"tool":"set_timer","args":{"seconds":007}}""",
            """{"tool":"set_timer","args":{"seconds":१२}}""",
            """{"tool":null}""",
            """{"tool":["get_time"]}""",
            """{"tool":"get_time","args":{"x":{"y":{"z":1}}}}""",
            """{"tool":"open_app","args":{"app":{"name":"x"}}}""",
            "{\"tool\":\"open_app\",\"args\":{\"app\":\"line\nbreak\"}}"
        ).forEach { assertEquals(ToolCallRejection.MALFORMED_JSON, rejected(it), it) }
    }

    @Test
    fun `structural problems are rejected with specific reasons`() {
        assertEquals(ToolCallRejection.EMPTY, rejected("   "))
        assertEquals(ToolCallRejection.TOO_LONG, rejected("""{"tool":"open_app","args":{"app":"${"a".repeat(300)}"}}"""))
        assertEquals(ToolCallRejection.NOT_AN_OBJECT, rejected("\"get_time\""))
        assertEquals(ToolCallRejection.UNEXPECTED_FIELD, rejected("""{"action":"get_time"}"""))
        assertEquals(ToolCallRejection.UNEXPECTED_FIELD, rejected("""{"tool":"get_time","why":"because"}"""))
        assertEquals(ToolCallRejection.UNEXPECTED_FIELD, rejected("""{"route":"qwen","tool":"get_time"}"""))
        assertEquals(ToolCallRejection.UNKNOWN_ROUTE, rejected("""{"route":"cloud"}"""))
        assertEquals(ToolCallRejection.UNKNOWN_TOOL, rejected("""{"tool":"send_money","args":{}}"""))
        assertEquals(ToolCallRejection.UNKNOWN_TOOL, rejected("""{"tool":"phone.info.battery"}"""))
    }

    @Test
    fun `argument problems are rejected`() {
        assertEquals(ToolCallRejection.UNKNOWN_ARGUMENT, rejected("""{"tool":"get_time","args":{"zone":"UTC"}}"""))
        assertEquals(ToolCallRejection.MISSING_ARGUMENT, rejected("""{"tool":"set_alarm","args":{"label":"gym"}}"""))
        assertEquals(ToolCallRejection.MISSING_ARGUMENT, rejected("""{"tool":"set_alarm"}"""))
        listOf(
            """{"tool":"set_alarm","args":{"time":"25:00"}}""",
            """{"tool":"set_alarm","args":{"time":"6 am"}}""",
            """{"tool":"set_alarm","args":{"time":"06:60"}}""",
            """{"tool":"set_alarm","args":{"time":"06:00","label":"${"x".repeat(41)}"}}""",
            """{"tool":"set_timer","args":{"seconds":0}}""",
            """{"tool":"set_timer","args":{"seconds":86401}}""",
            """{"tool":"set_timer","args":{"seconds":"five"}}""",
            """{"tool":"torch","args":{"on":"yes"}}""",
            """{"tool":"torch","args":{"on":"TRUE"}}""",
            """{"tool":"open_settings","args":{"page":"developer"}}""",
            """{"tool":"open_app","args":{"app":"   "}}""",
            """{"tool":"get_time","args":"none"}"""
        ).forEach { assertEquals(ToolCallRejection.INVALID_ARGUMENT_VALUE, rejected(it), it) }
    }

    @Test
    fun `clarify must name a required argument of a known tool`() {
        assertEquals(ToolCallRejection.INVALID_CLARIFY, rejected("""{"tool":"set_alarm","clarify":"label"}"""))
        assertEquals(ToolCallRejection.INVALID_CLARIFY, rejected("""{"tool":"set_alarm","clarify":"colour"}"""))
        assertEquals(ToolCallRejection.INVALID_CLARIFY, rejected("""{"tool":"set_alarm","clarify":1}"""))
        assertEquals(ToolCallRejection.UNKNOWN_TOOL, rejected("""{"tool":"book_cab","clarify":"time"}"""))
        assertEquals(ToolCallRejection.UNEXPECTED_FIELD, rejected("""{"clarify":"time"}"""))
    }

    @Test
    fun `restricting the registry hides tools without executors`() {
        val infoOnly = ToolCallParser(JarvisToolCatalog.v1().only(setOf("get_time", "get_battery")))
        assertIs<ToolCallParseResult.Accepted>(infoOnly.parse("""{"tool":"get_time"}"""))
        assertEquals(
            ToolCallRejection.UNKNOWN_TOOL,
            assertIs<ToolCallParseResult.Rejected>(infoOnly.parse("""{"tool":"torch","args":{"on":true}}""")).reason
        )
    }
}

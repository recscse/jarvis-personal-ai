package com.jarvis.core.routing

import com.jarvis.core.tools.JarvisToolCatalog
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull

class RuleRouterTest {
    private val router = RuleRouter(JarvisToolCatalog.v1())

    private fun toolFor(text: String): String? =
        (router.route(text) as? RouteDecision.DirectToolCall)?.call?.spec?.modelName

    @Test
    fun `english phrasings reach the right tool`() {
        mapOf(
            "What's the time?" to "get_time",
            "Hey JARVIS, what time is it now" to "get_time",
            "time please" to "get_time",
            "What's today's date?" to "get_date",
            "what day is it today" to "get_date",
            "What's my battery?" to "get_battery",
            "battery level" to "get_battery",
            "How much charge is left?" to "get_battery",
            "is my phone charging" to "get_battery",
            "how much storage do I have left" to "get_storage",
            "free storage" to "get_storage",
            "am I connected to the internet?" to "get_network",
            "which network am I on" to "get_network",
            "when is my next alarm" to "get_next_alarm",
            "do I have an alarm set?" to "get_next_alarm",
            "what's on my calendar today?" to "get_today_events",
            "do I have any meetings tomorrow" to "get_today_events"
        ).forEach { (text, tool) -> assertEquals(tool, toolFor(text), text) }
    }

    @Test
    fun `hinglish phrasings reach the right tool`() {
        mapOf(
            "battery kitni hai" to "get_battery",
            "battery kitni hai batao" to "get_battery",
            "kitna charge bacha hai" to "get_battery",
            "phone charge ho raha hai kya" to "get_battery",
            "time kya hua hai" to "get_time",
            "abhi kitne baje hain" to "get_time",
            "aaj ki date kya hai" to "get_date",
            "aaj kaun sa din hai" to "get_date",
            "storage kitna bacha hai" to "get_storage",
            "internet chal raha hai kya" to "get_network",
            "agla alarm kab hai" to "get_next_alarm",
            "kal ka schedule kya hai" to "get_today_events",
            "aaj koi meeting hai kya" to "get_today_events",
            "suno jarvis, battery kitni hai" to "get_battery"
        ).forEach { (text, tool) -> assertEquals(tool, toolFor(text), text) }
    }

    @Test
    fun `hindi phrasings reach the right tool`() {
        mapOf(
            "बैटरी कितनी है" to "get_battery",
            "बैटरी कितनी बची है?" to "get_battery",
            "समय क्या हुआ है" to "get_time",
            "अभी कितने बजे हैं" to "get_time",
            "आज की तारीख क्या है।" to "get_date",
            "आज कौन सा दिन है" to "get_date",
            "स्टोरेज कितना बचा है" to "get_storage",
            "इंटरनेट चल रहा है क्या" to "get_network",
            "अगला अलार्म कब है" to "get_next_alarm",
            "कल का शेड्यूल क्या है" to "get_today_events"
        ).forEach { (text, tool) -> assertEquals(tool, toolFor(text), text) }
    }

    @Test
    fun `calendar day argument is extracted`() {
        fun day(text: String) = assertIs<RouteDecision.DirectToolCall>(router.route(text), text).call.arguments["day"]
        assertEquals("today", day("what's on my calendar"))
        assertEquals("today", day("aaj ka schedule kya hai"))
        assertEquals("tomorrow", day("do I have any meetings tomorrow"))
        assertEquals("tomorrow", day("kal koi meeting hai kya"))
        assertEquals("tomorrow", day("कल का कार्यक्रम क्या है"))
    }

    @Test
    fun `questions that only mention a keyword go to conversation`() {
        listOf(
            "how does a lithium battery work",
            "what time is it in London",
            "tell me a story about time travel",
            "explain in two sentences what a CPU does",
            "kal ke liye ek short plan banao",
            "what is cloud storage",
            "why is my battery draining so fast",
            "open a bank account at the nearest branch",
            "turn the music up",
            "jarvis",
            "",
            "मुझे आज के लिए तीन काम सुझाओ"
        ).forEach { assertNull(router.route(it), it) }
    }

    @Test
    fun `only tools in the registry are routed`() {
        val batteryOnly = RuleRouter(JarvisToolCatalog.v1().only(setOf("get_battery")))
        assertEquals("get_battery", (batteryOnly.route("battery kitni hai") as RouteDecision.DirectToolCall).call.spec.modelName)
        assertNull(batteryOnly.route("what's the time"))
    }

    @Test
    fun `long inputs are left to the conversation model`() {
        val long = "battery " + "please ".repeat(40)
        assertNull(router.route(long))
    }

    @Test
    fun `turn router falls back to conversation`() {
        val turnRouter = TurnRouter(listOf(router))
        assertEquals(RouteDecision.Conversation, turnRouter.route("tell me a joke"))
        assertIs<RouteDecision.DirectToolCall>(turnRouter.route("battery"))
    }

    @Test
    fun `settings are validated`() {
        assertFailsWith<IllegalArgumentException> { RoutingSettings(maxRuleInputChars = 5) }
        assertFailsWith<IllegalArgumentException> { RoutingSettings(leadingFillers = listOf("Hey, Jarvis")) }
        assertFailsWith<IllegalArgumentException> { RoutingSettings(trailingFillers = listOf(" ")) }
        assertEquals("whats the time", normalizeUtterance("  What's   the TIME?! "))
    }
}

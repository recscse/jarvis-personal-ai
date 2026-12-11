package com.jarvis.core.routing

import com.jarvis.core.tools.AppNameResolver
import com.jarvis.core.tools.AppResolution
import com.jarvis.core.tools.InstalledApp
import com.jarvis.core.tools.JarvisToolCatalog
import java.time.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class PhoneControlRoutingTest {
    private val afternoon = LocalTime.of(15, 0)
    private val router = RuleRouter(JarvisToolCatalog.v1(), DefaultToolRules.v1 { afternoon })

    private fun call(text: String) = assertIs<RouteDecision.DirectToolCall>(router.route(text), text).call

    private fun assertCall(text: String, tool: String, vararg args: Pair<String, String>) {
        val call = call(text)
        assertEquals(tool, call.spec.modelName, text)
        assertEquals(mapOf(*args), call.arguments, text)
    }

    @Test
    fun `spoken times parse in three languages`() {
        val now = LocalTime.of(15, 0)
        mapOf(
            "6 am" to "06:00", "6 30 pm" to "18:30", "18 00" to "18:00", "7 baje shaam" to "19:00",
            "subah 6 baje" to "06:00", "kal subah 5 45" to "05:45", "raat 10 baje" to "22:00", "raat 2 baje" to "02:00",
            "dopahar 12 baje" to "12:00", "12 am" to "00:00", "saade 6 baje subah" to "06:30", "sawa 7 pm" to "19:15",
            "paune 8 baje subah" to "07:45", "सुबह 6 बजे" to "06:00", "शाम ७ बजे" to "19:00", "midnight" to "00:00",
            "noon" to "12:00", "6" to "18:00", "2" to "02:00", "4" to "16:00"
        ).forEach { (spoken, expected) -> assertEquals(expected, SpokenTime.parse(spoken, now), spoken) }
        assertEquals("06:00", SpokenTime.parse("6", LocalTime.of(22, 0)))
        listOf("gym", "25 baje", "6 75", "").forEach { assertNull(SpokenTime.parse(it, now), it) }
    }

    @Test
    fun `spoken durations parse and describe`() {
        mapOf(
            "5 minutes" to 300, "10 min" to 600, "1 hour 30 minutes" to 5_400, "90 seconds" to 90, "a minute" to 60,
            "an hour" to 3_600, "half an hour" to 1_800, "aadha ghanta" to 1_800, "dedh ghanta" to 5_400,
            "5 minute" to 300, "das 10 minat" to 600, "२ घंटे" to 7_200, "15 मिनट" to 900, "2 hours and 5 seconds" to 7_205
        ).forEach { (spoken, seconds) -> assertEquals(seconds, SpokenDuration.parse(spoken), spoken) }
        listOf("egg", "25 hours", "0 minutes", "", "banana minutes").forEach { assertNull(SpokenDuration.parse(it), it) }
        assertEquals("5 minutes", SpokenDuration.describe(300))
        assertEquals("1 hour and 30 minutes", SpokenDuration.describe(5_400))
        assertEquals("1 hour, 1 minute and 1 second", SpokenDuration.describe(3_661))
    }

    @Test
    fun `alarm commands route with parsed times`() {
        assertCall("set an alarm for 6 am", "set_alarm", "time" to "06:00")
        assertCall("Wake me up at 6:30", "set_alarm", "time" to "18:30")
        assertCall("alarm at 7 pm", "set_alarm", "time" to "19:00")
        assertCall("kal subah 6 baje ka alarm laga do", "set_alarm", "time" to "06:00")
        assertCall("6 baje ka alarm lagao", "set_alarm", "time" to "18:00")
        assertCall("मुझे सुबह 5 बजे का अलार्म लगा दो", "set_alarm", "time" to "05:00")
        assertCall("Hey Jarvis, set an alarm for 5:45 in the morning please", "set_alarm", "time" to "05:45")
    }

    @Test
    fun `alarm without a time asks for it`() {
        listOf("set an alarm", "alarm lagao", "अलार्म लगा दो", "set an alarm for gym").forEach { text ->
            val clarify = assertIs<RouteDecision.Clarify>(router.route(text), text).call
            assertEquals("set_alarm", clarify.spec.modelName)
            assertEquals("time", clarify.missingArgument)
        }
    }

    @Test
    fun `timer, torch and settings commands route`() {
        assertCall("set a timer for 5 minutes", "set_timer", "seconds" to "300")
        assertCall("start a 10 minute timer", "set_timer", "seconds" to "600")
        assertCall("5 minute ka timer laga do", "set_timer", "seconds" to "300")
        assertCall("aadha ghanta ka timer lagao", "set_timer", "seconds" to "1800")
        assertCall("10 मिनट का टाइमर लगाओ", "set_timer", "seconds" to "600")
        assertEquals("seconds", assertIs<RouteDecision.Clarify>(router.route("start a timer")).call.missingArgument)

        assertCall("turn on the torch", "torch", "on" to "true")
        assertCall("switch the flashlight off", "torch", "on" to "false")
        assertCall("torch jalao", "torch", "on" to "true")
        assertCall("flashlight band karo", "torch", "on" to "false")
        assertCall("टॉर्च जलाओ", "torch", "on" to "true")

        assertCall("open wifi settings", "open_settings", "page" to "wifi")
        assertCall("bluetooth settings kholo", "open_settings", "page" to "bluetooth")
        assertCall("show me the battery settings", "open_settings", "page" to "battery")
        assertCall("ब्लूटूथ की सेटिंग खोलो", "open_settings", "page" to "bluetooth")
    }

    @Test
    fun `open app commands route with the spoken name`() {
        assertCall("open WhatsApp", "open_app", "app" to "whatsapp")
        assertCall("launch the camera app", "open_app", "app" to "camera")
        assertCall("youtube kholo", "open_app", "app" to "youtube")
        assertCall("google maps chalao", "open_app", "app" to "google maps")
        assertCall("व्हाट्सएप खोलो", "open_app", "app" to "व्हाट्सएप")
        assertCall("open settings", "open_app", "app" to "settings")
        assertNull(router.route("open a bank account at the nearest branch"))
    }

    @Test
    fun `information questions are not mistaken for control`() {
        assertEquals("get_next_alarm", call("when is my next alarm").spec.modelName)
        assertEquals("get_battery", call("battery kitni hai").spec.modelName)
        assertNull(router.route("how do alarms work"))
    }

    @Test
    fun `app names resolve deterministically`() {
        val apps = listOf(
            InstalledApp("WhatsApp", "com.whatsapp"), InstalledApp("WhatsApp Business", "com.whatsapp.w4b"),
            InstalledApp("YouTube", "com.google.android.youtube"), InstalledApp("YouTube Music", "com.google.android.apps.youtube.music"),
            InstalledApp("Camera", "com.android.camera"), InstalledApp("Calculator", "com.android.calculator"),
            InstalledApp("Google Maps", "com.google.android.apps.maps"), InstalledApp("Settings", "com.android.settings"),
            InstalledApp("Spotify", "com.spotify.music")
        )
        val resolver = AppNameResolver()
        fun match(spoken: String) = (resolver.resolve(spoken, apps) as? AppResolution.Match)?.app?.id
        assertEquals("com.whatsapp", match("whatsapp"))
        assertEquals("com.whatsapp", match("WhatsApp app"))
        assertEquals("com.whatsapp", match("व्हाट्सएप"))
        assertEquals("com.whatsapp", match("whatsup"))
        assertEquals("com.whatsapp.w4b", match("whatsapp business"))
        assertEquals("com.google.android.youtube", match("youtube"))
        assertEquals("com.google.android.youtube", match("यूट्यूब"))
        assertEquals("com.google.android.apps.maps", match("maps"))
        assertEquals("com.android.calculator", match("calculater"))
        assertEquals("com.spotify.music", match("spotfy"))
        assertEquals("com.android.settings", match("सेटिंग्स"))
        val ambiguous = assertIs<AppResolution.Ambiguous>(resolver.resolve("you", apps))
        assertEquals(listOf("YouTube", "YouTube Music"), ambiguous.options.map { it.label })
        assertEquals(AppResolution.NotFound, resolver.resolve("door", apps))
        assertEquals(AppResolution.NotFound, resolver.resolve("", apps))
        assertEquals(AppResolution.NotFound, resolver.resolve("whatsapp", emptyList()))
    }
}

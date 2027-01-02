package com.jarvis.core.tools

import com.jarvis.core.domain.CapabilityId
import com.jarvis.core.domain.CapabilityManifest
import com.jarvis.core.domain.CapabilityRisk
import com.jarvis.core.domain.SideEffectClass

/**
 * The v1 tool declarations from SPECIALIST_MODELS_SPEC §4 (Batch A phone info, Batch B phone control).
 *
 * Declaring a tool here defines its contract for models, training data and evaluation. It does **not** make the tool
 * callable: the app registers a tool with the action pipeline only when it has an executor and verifier for it
 * (see [ToolRegistry.only]).
 */
object JarvisToolCatalog {

    fun v1(): ToolRegistry = ToolRegistry(phoneInfo() + phoneControl())

    /**
     * v1 plus the messaging tools. Micro-models stay bound to [v1] (its tools hash is unchanged); only rule routing and
     * execution use v2, until a v2 micro-model is trained.
     */
    fun v2(): ToolRegistry = ToolRegistry(phoneInfo() + phoneControl() + messaging())

    private fun messaging(): List<ToolSpec> = listOf(
        ToolSpec(
            manifest = manifest("phone.messages.read_messages", CapabilityRisk.PRIVATE_READ, SideEffectClass.NONE,
                approval = false, allowed = setOf("from")),
            domain = ToolDomain.PHONE_INFO,
            modelName = "read_messages",
            modelDescription = "Read the newest text messages aloud, optionally only from one sender.",
            args = listOf(ArgSpec("from", ArgType.STRING, required = false, description = "sender name or number to filter by", maxLength = 32)),
            lockTier = LockTier.PERSONAL,
            postcondition = "The newest messages were read from the phone's SMS inbox.",
            requiredAndroidPermissions = setOf("android.permission.READ_SMS"),
            replyTemplates = mapOf(
                "ok" to "{spoken}",
                "ok_none" to "You have no new messages.",
                "locked" to "You have {count} messages. Unlock your phone to hear them."
            )
        ),
        ToolSpec(
            manifest = manifest("phone.messages.get_otp", CapabilityRisk.PRIVATE_READ, SideEffectClass.NONE,
                approval = false, allowed = emptySet()),
            domain = ToolDomain.PHONE_INFO,
            modelName = "get_otp",
            modelDescription = "Read out the newest one-time code received in the last ten minutes.",
            args = emptyList(),
            lockTier = LockTier.SECRET,
            postcondition = "The newest verification code from the last ten minutes was found in received messages.",
            requiredAndroidPermissions = setOf("android.permission.READ_SMS"),
            replyTemplates = mapOf(
                "ok" to "Your code is {code}. It came from {sender}, {ago}.",
                "ok_none" to "I don't see a verification code from the last ten minutes.",
                "locked" to "Your phone is locked. Unlock it to hear the code."
            )
        ),
        ToolSpec(
            manifest = manifest("phone.messages.read_notifications", CapabilityRisk.PRIVATE_READ, SideEffectClass.NONE,
                approval = false, allowed = emptySet()),
            domain = ToolDomain.PHONE_INFO,
            modelName = "read_notifications",
            modelDescription = "Read out recent notifications from chat and other apps.",
            args = emptyList(),
            lockTier = LockTier.PERSONAL,
            postcondition = "Recent notifications were read from the notification listener.",
            replyTemplates = mapOf(
                "ok" to "{spoken}",
                "ok_none" to "You have no new notifications.",
                "no_access" to "I need notification access first. Open JARVIS settings and turn on notification access.",
                "locked" to "You have {count} notifications. Unlock your phone to hear them."
            )
        )
    )

    private fun phoneInfo(): List<ToolSpec> = listOf(
        info("get_time", "Current local time on the phone.", "The current local time was read from the device clock.",
            mapOf("ok" to "It's {time}.")),
        info("get_date", "Today's date and weekday.", "The current local date was read from the device clock.",
            mapOf("ok" to "Today is {date}.")),
        info("get_battery", "Battery level and whether the phone is charging.", "Battery level between 0 and 100 was read from Android.",
            mapOf("ok" to "Battery is at {percent} percent.", "ok_charging" to "Battery is at {percent} percent and charging.")),
        info("get_storage", "Free and total internal storage.", "Free and total storage were read with free not exceeding total.",
            mapOf("ok" to "You have {free} free of {total}.")),
        info("get_network", "Whether the phone is on Wi-Fi, mobile data or offline.", "The active network type was read from Android.",
            mapOf("ok" to "You're on {network}.", "ok_offline" to "You're not connected to any network.")),
        info("get_next_alarm", "Time of the next alarm set on the phone.", "The next alarm clock was read from Android.",
            mapOf("ok" to "Your next alarm is {when}.", "ok_none" to "You have no alarm set.")),
        ToolSpec(
            manifest = manifest("phone.info.today_events", CapabilityRisk.PRIVATE_READ, SideEffectClass.NONE,
                approval = false, allowed = setOf("day")),
            domain = ToolDomain.PHONE_INFO,
            modelName = "get_today_events",
            modelDescription = "Calendar events for today or tomorrow.",
            args = listOf(ArgSpec("day", ArgType.ENUM, required = false, description = "which day",
                enumValues = listOf("today", "tomorrow"))),
            lockTier = LockTier.PERSONAL,
            postcondition = "Calendar instances for the requested day were queried successfully.",
            requiredAndroidPermissions = setOf("android.permission.READ_CALENDAR"),
            replyTemplates = mapOf(
                "ok" to "You have {count} events {day}. First: {first}.",
                "ok_one" to "You have one event {day}: {first}.",
                "ok_none" to "You have nothing on your calendar {day}.",
                "locked" to "You have {count} events {day}. Unlock your phone for details."
            )
        )
    )

    private fun phoneControl(): List<ToolSpec> = listOf(
        control("open_app", "Open an installed app by name.",
            listOf(ArgSpec("app", ArgType.APP_NAME, required = true, description = "the app name as spoken", maxLength = 48)),
            "Android accepted a launch request for the resolved app.",
            mapOf("requested" to "Opening {app}.", "not_found" to "I couldn't find an app called {app}.",
                "clarify_app" to "Which app should I open?")),
        control("set_alarm", "Set an alarm in the phone's clock app.",
            listOf(
                ArgSpec("time", ArgType.TIME_OF_DAY, required = true, description = "alarm time as HH:mm, 24-hour"),
                ArgSpec("label", ArgType.STRING, required = false, description = "short alarm label", maxLength = 40)
            ),
            "The phone's next alarm clock matches the requested time.",
            mapOf("ok" to "Alarm set for {time}.", "requested" to "I've asked the clock app to set an alarm for {time}.",
                "no_clock" to "I couldn't find a clock app that accepts alarms.",
                "clarify_time" to "For what time?")),
        control("set_timer", "Start a countdown timer in the phone's clock app.",
            listOf(ArgSpec("seconds", ArgType.DURATION_SECONDS, required = true, description = "timer length in seconds",
                minInt = 1, maxInt = 86_400)),
            "Android accepted a timer request for the requested duration.",
            mapOf("requested" to "I've asked the clock app to start a timer for {duration}.",
                "clarify_seconds" to "For how long?")),
        control("torch", "Turn the torch (flashlight) on or off.",
            listOf(ArgSpec("on", ArgType.BOOLEAN, required = true, description = "true to turn on, false to turn off")),
            "The torch reports the requested on/off state.",
            mapOf("ok" to "Torch is {state}.", "no_torch" to "This phone doesn't have a torch I can control.",
                "busy" to "The torch is in use by the camera right now.")),
        control("open_settings", "Open a page of the phone's settings.",
            listOf(ArgSpec("page", ArgType.ENUM, required = true, description = "settings page",
                enumValues = listOf("wifi", "bluetooth", "display", "sound", "battery", "apps"))),
            "Android accepted a request to open the requested settings page.",
            mapOf("requested" to "Opening {page} settings.", "clarify_page" to "Which settings page?"))
    )

    private fun info(name: String, description: String, postcondition: String, replies: Map<String, String>) = ToolSpec(
        manifest = manifest("phone.info.${name.removePrefix("get_")}", CapabilityRisk.PUBLIC_READ, SideEffectClass.NONE,
            approval = false, allowed = emptySet()),
        domain = ToolDomain.PHONE_INFO,
        modelName = name,
        modelDescription = description,
        args = emptyList(),
        lockTier = LockTier.HARMLESS,
        postcondition = postcondition,
        replyTemplates = replies
    )

    private fun control(
        name: String, description: String, args: List<ArgSpec>, postcondition: String, replies: Map<String, String>
    ) = ToolSpec(
        manifest = manifest("phone.control.$name", CapabilityRisk.REVERSIBLE_LOCAL_WRITE, SideEffectClass.REVERSIBLE_LOCAL,
            approval = false, allowed = args.map { it.name }.toSet(), required = args.filter { it.required }.map { it.name }.toSet()),
        domain = ToolDomain.PHONE_CONTROL,
        modelName = name,
        modelDescription = description,
        args = args,
        lockTier = LockTier.HARMLESS,
        postcondition = postcondition,
        replyTemplates = replies
    )

    private fun manifest(
        id: String, risk: CapabilityRisk, sideEffect: SideEffectClass, approval: Boolean,
        allowed: Set<String>, required: Set<String> = emptySet()
    ) = CapabilityManifest(
        id = CapabilityId(id),
        version = 1,
        description = id,
        risk = risk,
        sideEffectClass = sideEffect,
        requiresApproval = approval,
        allowedArgumentNames = allowed,
        requiredArgumentNames = required
    )
}

/** Entry point for `./gradlew :core:exportToolSchema`: writes the v1 schema to the path given as the first argument. */
object ToolSchemaExportMain {
    @JvmStatic
    fun main(args: Array<String>) {
        require(args.size == 1) { "Usage: ToolSchemaExportMain <output-file>" }
        val output = java.io.File(args[0])
        output.parentFile?.mkdirs()
        output.writeText(ToolSchemaExporter().export(JarvisToolCatalog.v1()), Charsets.UTF_8)
        println("Wrote ${output.path}")
    }
}

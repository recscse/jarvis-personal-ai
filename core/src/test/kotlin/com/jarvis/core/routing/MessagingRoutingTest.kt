package com.jarvis.core.routing

import com.jarvis.core.tools.JarvisToolCatalog
import com.jarvis.core.tools.LockTier
import com.jarvis.core.tools.ReplyComposer
import com.jarvis.core.domain.ExecutionId
import com.jarvis.core.domain.ExecutionResult
import com.jarvis.core.domain.ExecutionStatus
import com.jarvis.core.domain.SideEffectState
import com.jarvis.core.domain.VerificationResult
import com.jarvis.core.domain.VerificationStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class MessagingRoutingTest {
    private val registry = JarvisToolCatalog.v2()
    private val router = RuleRouter(registry, DefaultToolRules.v2())

    private fun call(text: String) = (router.route(text) as? RouteDecision.DirectToolCall)?.call

    @Test
    fun `v2 adds three tools and leaves v1 unchanged`() {
        assertEquals(JarvisToolCatalog.v1().specs.size + 3, registry.specs.size)
        assertNotNull(registry.find("read_messages"))
        assertEquals(LockTier.SECRET, registry.find("get_otp")!!.lockTier)
    }

    @Test
    fun `message phrasings in english hinglish and hindi`() {
        listOf(
            "read my messages", "Read my new messages please", "do I have any new messages", "check my texts",
            "what's my latest message", "mere messages padho", "koi naya message aaya hai", "naye messages sunao",
            "मेरे मैसेज पढ़ो", "कोई नया मैसेज आया है", "मैसेज सुनाओ"
        ).forEach { assertEquals("read_messages", call(it)?.spec?.modelName, it) }
    }

    @Test
    fun `a sender can be named`() {
        assertEquals("mom", call("read my messages from mom")?.arguments?.get("from"))
        assertEquals("hdfc", call("any message from hdfc")?.arguments?.get("from"))
    }

    @Test
    fun `otp phrasings`() {
        listOf(
            "what's my OTP", "what is the latest otp", "read my OTP", "do I have an otp", "tell me my OTP",
            "mera otp kya hai", "otp batao", "otp aaya kya", "मेरा ओटीपी क्या है", "कोई ओटीपी आया है"
        ).forEach { assertEquals("get_otp", call(it)?.spec?.modelName, it) }
    }

    @Test
    fun `notification phrasings`() {
        listOf(
            "read my notifications", "do I have any notifications", "koi notification aaya hai",
            "mere notifications padho", "मेरे नोटिफिकेशन सुनाओ"
        ).forEach { assertEquals("read_notifications", call(it)?.spec?.modelName, it) }
    }

    @Test
    fun `opening an app and ordinary questions are not hijacked`() {
        assertEquals("open_app", call("open messages")?.spec?.modelName)
        assertEquals("open_app", call("open whatsapp")?.spec?.modelName)
        assertNull(call("how do text messages work"))
        assertNull(call("what does otp stand for"))
    }

    @Test
    fun `a locked phone hides messages but an otp follows the owner setting`() {
        fun replyFor(tool: String, output: Map<String, String>, speakSecret: Boolean): String {
            val composer = ReplyComposer(speakSecretWhenLocked = { speakSecret })
            return composer.compose(
                registry.find(tool)!!,
                ExecutionResult(ExecutionId("e"), ExecutionStatus.SUCCEEDED, SideEffectState.NOT_STARTED, output),
                VerificationResult(VerificationStatus.VERIFIED, "p", emptyList(), emptySet(), "t"),
                deviceLocked = true
            )
        }
        val otp = mapOf("code" to "4 8 2 9 1 7", "sender" to "H D F C", "ago" to "just now")
        assertEquals("Your phone is locked. Unlock it to hear the code.", replyFor("get_otp", otp, speakSecret = false))
        assertEquals("Your code is 4 8 2 9 1 7. It came from H D F C, just now.", replyFor("get_otp", otp, speakSecret = true))
        assertEquals(
            "You have 3 messages. Unlock your phone to hear them.",
            replyFor("read_messages", mapOf("count" to "3", "spoken" to "secret text"), speakSecret = true)
        )
    }
}

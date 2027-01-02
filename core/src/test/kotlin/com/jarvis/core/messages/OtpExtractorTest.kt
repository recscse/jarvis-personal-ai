package com.jarvis.core.messages

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class OtpExtractorTest {
    @Test
    fun `finds the code in common messages`() {
        mapOf(
            "Your OTP is 482917. Do not share it." to "482917",
            "482917 is your verification code for Amazon" to "482917",
            "Rs 1500 debited from A/c XX1234. Use OTP 778899 to confirm" to "778899",
            "Use code 4821 (valid till 2025)" to "4821",
            "G-123456 is your Google verification code" to "123456",
            "आपका ओटीपी 123456 है" to "123456",
            "Your login code is 4821. Valid 10 min. Ref 88221" to "4821",
            "OTP 5566 for txn of INR 5000 at Swiggy" to "5566",
            "Dear customer, 123456 is the OTP. Valid on 12-05-2025" to "123456",
            "Your PIN is 1234" to "1234",
            "OTP for payment of Rs.2000 is 902134" to "902134",
            "Your card ending 4455 OTP is 731920" to "731920"
        ).forEach { (text, code) -> assertEquals(code, OtpExtractor.extract(text), text) }
    }

    @Test
    fun `returns null rather than guessing`() {
        listOf(
            "Your balance is Rs. 24500.00",
            "Order 123456 shipped",
            "Call 9812345678 for code",
            "Hi, how are you? see you at 5",
            ""
        ).forEach { assertNull(OtpExtractor.extract(it), it) }
    }

    @Test
    fun `digits are spoken one by one`() {
        assertEquals("4 8 2 9 1 7", OtpExtractor.spoken("482917"))
    }
}

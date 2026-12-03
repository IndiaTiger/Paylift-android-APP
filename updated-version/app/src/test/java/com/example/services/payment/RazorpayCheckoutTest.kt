package com.example.services.payment

import com.example.core.AppError
import com.example.services.CheckoutResult
import com.example.services.PaymentOrder
import com.example.services.PaymentStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure checks around the SDK. The SDK's own checkout UI needs a device and a Razorpay account. */
class RazorpayCheckoutTest {
    private fun order(provider: String = "razorpay", key: String? = "key_a") =
        PaymentOrder("pay_1", provider, "order_1", 500, PaymentStatus.PENDING, key)

    @Test
    fun `accepts a razorpay order with a matching or unpinned key`() {
        assertNull(RazorpayCheckout.validate(order(), ""))
        assertNull(RazorpayCheckout.validate(order(), "key_a"))
    }

    @Test
    fun `refuses another provider, a missing key and a different key`() {
        assertTrue(RazorpayCheckout.validate(order(provider = "test"), "") is AppError.NotConfigured)
        assertTrue(RazorpayCheckout.validate(order(key = null), "") is AppError.NotConfigured)
        assertTrue(RazorpayCheckout.validate(order(), "key_b") is AppError.NotConfigured)
    }

    @Test
    fun `incomplete success data is a failure`() {
        assertEquals(CheckoutResult.Completed("p", "s"), RazorpayCheckout.success("p", "s"))
        assertTrue(RazorpayCheckout.success("p", null) is CheckoutResult.Failed)
        assertTrue(RazorpayCheckout.success("", "s") is CheckoutResult.Failed)
    }
}

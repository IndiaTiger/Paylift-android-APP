package com.example.di

import com.example.api.ApiClient
import com.example.config.AppConfig
import com.example.services.NotConfiguredPaymentCheckout
import com.example.services.PaymentCheckout
import com.example.services.payment.RazorpayCheckout
import okhttp3.Interceptor

/**
 * RELEASE wiring. No test gateway, no HTTP logging, no dev tools exist in this source set.
 *
 * PAYMENT_PROVIDER=razorpay enables Razorpay Checkout; otherwise payments report themselves as
 * not configured. The result is sent to POST /payments/verify; only the server can credit the wallet.
 */
object VariantModule {
    fun interceptors(): List<Interceptor> = emptyList()

    @Suppress("UNUSED_PARAMETER")
    fun paymentCheckout(context: android.content.Context, client: ApiClient, config: AppConfig): PaymentCheckout =
        RazorpayCheckout.createIfSelected(context, config) ?: NotConfiguredPaymentCheckout()

    /** Release always uses the remote backend. */
    @Suppress("UNUSED_PARAMETER")
    fun createContainer(context: android.content.Context, config: AppConfig): AppContainer? = null
}

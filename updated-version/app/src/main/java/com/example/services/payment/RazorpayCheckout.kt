package com.example.services.payment

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.example.config.AppConfig
import com.example.core.AppError
import com.example.core.Outcome
import com.example.services.CheckoutResult
import com.example.services.PaymentCheckout
import com.example.services.PaymentOrder
import com.razorpay.Checkout
import com.razorpay.PaymentData
import com.razorpay.PaymentResultWithDataListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Razorpay Standard Checkout, for test and live mode. It only collects the payment: the backend
 * creates the order, checks the signature and capture, and credits the wallet. The public key id
 * comes from the backend's order, and no secret exists in the app.
 *
 * If the process dies during checkout, the pending payment saved by PaymentRepository is
 * reconciled with the server at the next start.
 */
class RazorpayCheckout private constructor(
    private val appContext: Context,
    private val expectedKey: String,
) : PaymentCheckout {
    override val providerLabel: String = "Razorpay"
    override val isAvailable: Boolean = true

    override suspend fun launch(order: PaymentOrder): Outcome<CheckoutResult> {
        validate(order, expectedKey)?.let { return Outcome.Failure(it) }
        val pending = CompletableDeferred<CheckoutResult>()
        return withContext(Dispatchers.Main) {
            RazorpayCheckoutActivity.pending = pending
            try {
                appContext.startActivity(
                    Intent(appContext, RazorpayCheckoutActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        .putExtra(RazorpayCheckoutActivity.EXTRA_KEY, order.publicKey)
                        .putExtra(RazorpayCheckoutActivity.EXTRA_ORDER, order.providerOrderId)
                        .putExtra(RazorpayCheckoutActivity.EXTRA_AMOUNT, order.amountPaise)
                )
                Outcome.Success(pending.await())
            } finally {
                if (RazorpayCheckoutActivity.pending === pending) RazorpayCheckoutActivity.pending = null
            }
        }
    }

    companion object {
        const val PROVIDER = "razorpay"

        /** Null unless this build selected Razorpay (PAYMENT_PROVIDER=razorpay). */
        fun createIfSelected(context: Context, config: AppConfig): PaymentCheckout? =
            if (config.paymentProvider.equals(PROVIDER, ignoreCase = true)) {
                RazorpayCheckout(context.applicationContext, config.paymentPublicKey)
            } else {
                null
            }

        /** Refuses orders from another provider, without a key id, or with an unexpected key id. */
        internal fun validate(order: PaymentOrder, expectedKey: String): AppError? {
            val key = order.publicKey
            return when {
                order.provider != PROVIDER || key.isNullOrBlank() ->
                    AppError.NotConfigured("PAYMENT_PROVIDER", "The server is not set up for Razorpay payments")
                expectedKey.isNotBlank() && key != expectedKey ->
                    AppError.NotConfigured("PAYMENT_PROVIDER", "The app and server use different Razorpay keys")
                else -> null
            }
        }

        /** Maps the SDK's success data. Incomplete data is never treated as a success. */
        internal fun success(paymentId: String?, signature: String?): CheckoutResult =
            if (paymentId.isNullOrBlank() || signature.isNullOrBlank()) CheckoutResult.Failed("Incomplete payment response")
            else CheckoutResult.Completed(paymentId, signature)
    }
}

/** Transparent host for the Razorpay SDK, which needs an Activity to report its result to. */
class RazorpayCheckoutActivity : Activity(), PaymentResultWithDataListener {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // After process death nothing waits for the result; the server reconciles the payment.
        if (pending == null) {
            finish()
            return
        }
        if (savedInstanceState != null) return // recreated while checkout is already open
        try {
            val checkout = Checkout()
            checkout.setKeyID(intent.getStringExtra(EXTRA_KEY))
            checkout.open(
                this,
                JSONObject()
                    .put("name", "PayLift")
                    .put("description", "Wallet top-up")
                    .put("order_id", intent.getStringExtra(EXTRA_ORDER))
                    .put("currency", "INR")
                    .put("amount", intent.getLongExtra(EXTRA_AMOUNT, 0)),
            )
        } catch (_: Exception) {
            deliver(CheckoutResult.Failed("Couldn't open Razorpay checkout"))
        }
    }

    override fun onPaymentSuccess(razorpayPaymentId: String?, data: PaymentData?) =
        deliver(RazorpayCheckout.success(razorpayPaymentId ?: data?.paymentId, data?.signature))

    override fun onPaymentError(code: Int, response: String?, data: PaymentData?) =
        deliver(if (code == Checkout.PAYMENT_CANCELED) CheckoutResult.Cancelled else CheckoutResult.Failed("Payment failed (code $code)"))

    private fun deliver(result: CheckoutResult) {
        pending?.complete(result)
        finish()
    }

    override fun onDestroy() {
        // Closed without a callback: treat it as cancelled so top-up cannot wait forever. The
        // server still credits the wallet if the payment goes through.
        if (isFinishing) pending?.complete(CheckoutResult.Cancelled)
        super.onDestroy()
    }

    internal companion object {
        const val EXTRA_KEY = "key"
        const val EXTRA_ORDER = "order"
        const val EXTRA_AMOUNT = "amount"

        /** The single checkout in progress (top-ups are serialized by PaymentRepository). */
        @Volatile
        var pending: CompletableDeferred<CheckoutResult>? = null
    }
}

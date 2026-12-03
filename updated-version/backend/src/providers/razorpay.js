'use strict';
// Razorpay adapter (Orders, Payments and Refunds REST APIs). The same code serves test mode
// (rzp_test_*) and live mode (rzp_live_*); config.js ties each mode to its environment.
// Key secret and webhook secret never leave this process.
const { hmacHex, safeEqual, ApiError } = require('../util');
const { requestJson, basicAuth } = require('./http');

function razorpayAdapter(cfg) {
  const call = (method, path, body, headers = {}) => requestJson(`${cfg.razorpayApiUrl}${path}`, {
    method,
    errorCode: 'PAYMENT_UPSTREAM_ERROR',
    headers: {
      Authorization: basicAuth(cfg.paymentKeyId, cfg.paymentKeySecret),
      ...(body ? { 'Content-Type': 'application/json' } : {}),
      ...headers,
    },
    body: body ? JSON.stringify(body) : undefined,
  });

  return {
    name: 'razorpay',
    publicKey: cfg.paymentKeyId,
    // An order can still be paid after the user closes checkout or one attempt fails (late UPI
    // confirmation, second attempt), so neither event may close it.
    attemptFailureIsFinal: false,

    // Capture follows the account's Payment Capture setting; it must be automatic (docs).
    async createOrder(amountPaise) {
      const o = await call('POST', '/orders', { amount: amountPaise, currency: 'INR' });
      if (!o.id || o.amount !== amountPaise || o.currency !== 'INR') {
        throw new ApiError(502, 'PAYMENT_UPSTREAM_ERROR', 'Provider returned a mismatched order');
      }
      return { providerOrderId: o.id, amountPaise };
    },

    verifyCheckoutSignature(orderId, paymentId, signature) {
      return safeEqual(hmacHex(cfg.paymentKeySecret, `${orderId}|${paymentId}`), signature);
    },

    /** Captured payment for an order, or null. A valid signature alone may only mean "authorized". */
    async findCaptured(orderId) {
      const list = await call('GET', `/orders/${encodeURIComponent(orderId)}/payments`);
      const p = (list.items || []).find((x) => x.status === 'captured' && x.order_id === orderId);
      return p ? { providerPaymentId: p.id, amountPaise: p.amount, currency: p.currency } : null;
    },

    verifyWebhook: (rawBody, headers) => safeEqual(hmacHex(cfg.paymentWebhookSecret, rawBody), headers['x-razorpay-signature'] || ''),

    parseWebhook(event, headers) {
      const p = event.payload?.payment?.entity;
      return {
        id: headers['x-razorpay-event-id'],
        type: event.event,
        orderId: p?.order_id,
        providerPaymentId: p?.id,
        amountPaise: p?.amount,
        currency: p?.currency,
      };
    },

    /** `idempotencyKey` makes a retry after a lost response return the original refund. */
    async refund(providerPaymentId, amountPaise, idempotencyKey) {
      const r = await call('POST', `/payments/${encodeURIComponent(providerPaymentId)}/refund`, { amount: amountPaise },
        { 'X-Refund-Idempotency': idempotencyKey });
      if (!r.id || r.amount !== amountPaise) throw new ApiError(502, 'PAYMENT_UPSTREAM_ERROR', 'Provider returned a mismatched refund');
      if (r.status === 'failed') throw new ApiError(502, 'REFUND_FAILED', 'Provider reported the refund as failed');
      return { providerRefundId: r.id };
    },
  };
}

module.exports = { razorpayAdapter };

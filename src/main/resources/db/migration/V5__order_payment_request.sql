-- Set before the first call to Payments. From then on only the payment outcome can
-- release the seats: the expiration job ignores the order.
ALTER TABLE orders ADD COLUMN payment_requested_at TIMESTAMPTZ;

DROP INDEX idx_orders_payment_expiration;
CREATE INDEX idx_orders_payment_expiration
    ON orders (expires_at, id)
    WHERE status = 'PENDING_PAYMENT' AND payment_requested_at IS NULL;

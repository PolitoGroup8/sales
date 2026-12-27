-- =====================================================
-- ORDER CUSTOMER CONTACT
-- =====================================================

ALTER TABLE orders
    ADD COLUMN customer_email VARCHAR(254),
    ADD COLUMN customer_name VARCHAR(200);

-- =====================================================
-- ORDER CREATION IDEMPOTENCY
-- =====================================================

CREATE TABLE order_idempotency_keys (

                                        customer_id UUID NOT NULL,

                                        idempotency_key VARCHAR(64) NOT NULL,

                                        request_hash CHAR(64) NOT NULL,

                                        order_id UUID NOT NULL,

                                        response_body JSONB NOT NULL,

                                        created_at TIMESTAMPTZ NOT NULL
                                            DEFAULT CURRENT_TIMESTAMP,

                                        expires_at TIMESTAMPTZ NOT NULL,

                                        CONSTRAINT pk_order_idempotency_keys
                                            PRIMARY KEY (customer_id, idempotency_key),

                                        CONSTRAINT fk_idempotency_order
                                            FOREIGN KEY (order_id)
                                                REFERENCES orders(id),

                                        CONSTRAINT chk_idempotency_key_length
                                            CHECK (char_length(idempotency_key) >= 8),

                                        CONSTRAINT chk_idempotency_expiration
                                            CHECK (expires_at > created_at)
);

CREATE INDEX idx_order_idempotency_expiration
    ON order_idempotency_keys(expires_at);
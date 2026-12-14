-- =====================================================
-- HOLDS
-- =====================================================

CREATE TABLE holds (
                       id UUID PRIMARY KEY DEFAULT gen_random_uuid(),

                       sales_session_id UUID NOT NULL,
                       customer_id UUID NOT NULL,

                       total_amount VARCHAR(10) NOT NULL,
                       currency CHAR(3) NOT NULL DEFAULT 'EUR',

                       status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',

                       created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
                       expires_at TIMESTAMPTZ NOT NULL,

                       CONSTRAINT fk_holds_sales_session
                           FOREIGN KEY (sales_session_id)
                               REFERENCES sales_sessions(id),

                       CONSTRAINT chk_holds_total_amount
                           CHECK (total_amount ~ '^\d+(\.\d+)?$'
                               AND total_amount::NUMERIC >= 0),

    CONSTRAINT chk_holds_currency
        CHECK (currency = 'EUR'),
-- Se dobbiamo accettare anche le altre valute la riga è questa: CHECK (currency IN ('EUR', 'USD', 'JPY', 'GBP')),

    CONSTRAINT chk_holds_status
        CHECK (status IN (
            'ACTIVE',
            'EXPIRED',
            'RELEASED',
            'CONVERTED'
        )),

    CONSTRAINT chk_holds_expiration
        CHECK (expires_at > created_at)
);

-- =====================================================
-- HOLD ITEMS
-- =====================================================

CREATE TABLE hold_items (
                            id UUID PRIMARY KEY DEFAULT gen_random_uuid(),

                            hold_id UUID NOT NULL,
                            sales_seat_id UUID NOT NULL,

                            unit_price VARCHAR(10) NOT NULL,

                            CONSTRAINT fk_hold_items_hold
                                FOREIGN KEY (hold_id)
                                    REFERENCES holds(id),

                            CONSTRAINT fk_hold_items_seat
                                FOREIGN KEY (sales_seat_id)
                                    REFERENCES session_seats(id),

                            CONSTRAINT uq_hold_items_seat
                                UNIQUE (hold_id, sales_seat_id),

                            CONSTRAINT chk_hold_items_unit_price
                                CHECK (unit_price ~ '^\d+(\.\d+)?$'
                                    AND unit_price::NUMERIC >= 0)
    );

-- =====================================================
-- HOLD INDEXES
-- =====================================================

CREATE INDEX idx_holds_active_expiration
    ON holds(expires_at, id)
    WHERE status = 'ACTIVE';

-- =====================================================
-- ORDERS AND HOLDS
-- =====================================================

ALTER TABLE orders
    ADD COLUMN hold_id UUID,

    ADD CONSTRAINT fk_orders_hold
        FOREIGN KEY (hold_id)
            REFERENCES holds(id),

    ADD CONSTRAINT uq_orders_hold
        UNIQUE (hold_id);
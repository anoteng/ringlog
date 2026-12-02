-- Vipps ePayment per seller: API keys (secrets encrypted with VIPPS_ENC_KEY)
CREATE TABLE sales_vipps (
    user_id INT NOT NULL PRIMARY KEY,
    env ENUM('test','prod') NOT NULL DEFAULT 'test',
    msn VARCHAR(10) NOT NULL,
    client_id VARCHAR(100) NOT NULL,
    client_secret TEXT NOT NULL,
    subscription_key TEXT NOT NULL,
    pay_enabled TINYINT NOT NULL DEFAULT 0,
    webhook_id VARCHAR(100) NULL,
    webhook_secret TEXT NULL,
    verified_at DATETIME NULL,
    last_error VARCHAR(500) NULL,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_sales_vipps_user FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- The order's Vipps payment (one active reference per order)
ALTER TABLE sales_orders
    ADD COLUMN vipps_ref VARCHAR(64) NULL,
    ADD COLUMN vipps_env VARCHAR(4) NULL,
    ADD COLUMN vipps_state VARCHAR(16) NULL,
    ADD COLUMN vipps_authorized INT NOT NULL DEFAULT 0,
    ADD COLUMN vipps_captured INT NOT NULL DEFAULT 0,
    ADD COLUMN vipps_cancelled INT NOT NULL DEFAULT 0,
    ADD COLUMN vipps_refunded INT NOT NULL DEFAULT 0,
    ADD UNIQUE KEY uq_sales_orders_vipps_ref (vipps_ref);

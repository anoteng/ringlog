-- Egg sales: settings, stock pools, products, orders (waiting list)
CREATE TABLE IF NOT EXISTS sales_settings (
  user_id       INT NOT NULL PRIMARY KEY,
  enabled       TINYINT NOT NULL DEFAULT 0,
  intro         TEXT NULL,
  contact_info  TEXT NULL,
  notify        TINYINT NOT NULL DEFAULT 1,
  vipps_allowed TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT fk_ss_user FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS sales_pools (
  id            INT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  user_id       INT NOT NULL,
  name          VARCHAR(100) NOT NULL,
  stock         INT NOT NULL DEFAULT 0,
  saleable_pct  TINYINT NOT NULL DEFAULT 100,
  created_at    DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT fk_sp_user FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS sales_pool_flocks (
  pool_id   INT NOT NULL,
  flock_id  INT NOT NULL,
  PRIMARY KEY (pool_id, flock_id),
  CONSTRAINT fk_spf_pool  FOREIGN KEY (pool_id)  REFERENCES sales_pools(id) ON DELETE CASCADE,
  CONSTRAINT fk_spf_flock FOREIGN KEY (flock_id) REFERENCES flocks(id)      ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS sales_products (
  id            INT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  pool_id       INT NOT NULL,
  name          VARCHAR(100) NOT NULL,
  pack_size     INT NOT NULL,
  price         INT NOT NULL,          -- øre
  price_return  INT NULL,              -- øre when packaging is returned; NULL = no return option
  active        TINYINT NOT NULL DEFAULT 1,
  CONSTRAINT fk_spr_pool FOREIGN KEY (pool_id) REFERENCES sales_pools(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS sales_orders (
  id                 INT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  seller_id          INT NOT NULL,
  product_id         INT NOT NULL,
  quantity           INT NOT NULL,
  eggs               INT NOT NULL,
  returns_packaging  TINYINT NOT NULL DEFAULT 0,
  unit_price         INT NOT NULL,     -- øre per pack at order time
  customer_name      VARCHAR(100) NOT NULL,
  customer_email     VARCHAR(254) NULL,
  customer_phone     VARCHAR(30) NULL,
  delivery           VARCHAR(10) NOT NULL DEFAULT 'pickup',
  delivery_note      VARCHAR(500) NULL,
  customer_note      TEXT NULL,
  seller_note        TEXT NULL,
  status             VARCHAR(12) NOT NULL,
  token              VARCHAR(64) NOT NULL,
  lang               VARCHAR(5) NOT NULL DEFAULT 'nb',
  source             VARCHAR(10) NOT NULL DEFAULT 'web',
  ip                 VARCHAR(64) NULL,
  est_override       DATE NULL,
  created_at         DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  queued_at          DATETIME NULL,
  ready_at           DATETIME NULL,
  delivered_at       DATETIME NULL,
  cancelled_at       DATETIME NULL,
  UNIQUE KEY uq_token (token),
  KEY idx_seller_status (seller_id, status),
  KEY idx_ip (ip, created_at),
  CONSTRAINT fk_so_seller  FOREIGN KEY (seller_id)  REFERENCES users(id) ON DELETE CASCADE,
  CONSTRAINT fk_so_product FOREIGN KEY (product_id) REFERENCES sales_products(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS sales_stock_log (
  id          INT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  pool_id     INT NOT NULL,
  delta       INT NOT NULL,
  reason      VARCHAR(12) NOT NULL,    -- add, adjust, ready, unready
  order_id    INT NULL,
  created_at  DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_pool (pool_id, created_at),
  CONSTRAINT fk_ssl_pool FOREIGN KEY (pool_id) REFERENCES sales_pools(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Display name for the seller on the public order page and in emails (falls back to username)
ALTER TABLE sales_settings ADD COLUMN shop_name VARCHAR(100) NULL AFTER enabled;

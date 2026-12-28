-- Optional translations of seller-written texts: JSON objects like {"en": "...", "nl": "..."}.
-- The base column is used for languages without a translation.
ALTER TABLE sales_settings ADD COLUMN intro_i18n TEXT NULL;
ALTER TABLE sales_pools ADD COLUMN name_i18n TEXT NULL;
ALTER TABLE sales_products ADD COLUMN name_i18n TEXT NULL;

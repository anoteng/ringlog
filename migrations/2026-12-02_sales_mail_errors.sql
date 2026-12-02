-- Last failed email for a seller's orders (cleared on the next successful send), shown as a warning
ALTER TABLE sales_settings
    ADD COLUMN mail_failed_at DATETIME NULL,
    ADD COLUMN mail_error VARCHAR(200) NULL;

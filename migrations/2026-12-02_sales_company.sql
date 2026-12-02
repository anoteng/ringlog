-- Seller's business details and terms of sale, shown on the public pages (required by Vipps)
ALTER TABLE sales_settings
    ADD COLUMN legal_name VARCHAR(150) NULL,
    ADD COLUMN org_number VARCHAR(20) NULL,
    ADD COLUMN address VARCHAR(300) NULL,
    ADD COLUMN phone VARCHAR(30) NULL,
    ADD COLUMN contact_email VARCHAR(254) NULL,
    ADD COLUMN terms TEXT NULL;

-- Shared access to a seller's egg shop: view (read only), edit (stock + orders), full (all but Vipps keys and sharing)
CREATE TABLE sales_shares (
    id INT AUTO_INCREMENT PRIMARY KEY,
    owner_id INT NOT NULL,
    grantee_id INT NOT NULL,
    level ENUM('view','edit','full') NOT NULL DEFAULT 'view',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uq_sales_shares (owner_id, grantee_id),
    CONSTRAINT fk_ssh_owner FOREIGN KEY (owner_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT fk_ssh_grantee FOREIGN KEY (grantee_id) REFERENCES users(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

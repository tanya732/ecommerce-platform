-- V2: seed a few products so the UI has something to show on first boot.
INSERT INTO products (name, description, price, sku, created_at, updated_at, version) VALUES
    ('Mechanical Keyboard', 'Hot-swappable 75% mechanical keyboard', 129.99, 'KB-75-001', now(), now(), 0),
    ('Wireless Mouse',      'Ergonomic wireless mouse, 4000 DPI',      49.99,  'MS-ERG-002', now(), now(), 0),
    ('27" 4K Monitor',      '27 inch 4K IPS display, 144Hz',          399.00, 'MON-4K-003', now(), now(), 0),
    ('USB-C Hub',           '7-in-1 USB-C hub with HDMI + PD',         59.95,  'HUB-7N1-004', now(), now(), 0);

INSERT INTO inventory (product_id, available_quantity, reserved_quantity, version)
SELECT id, 100, 0, 0 FROM products;

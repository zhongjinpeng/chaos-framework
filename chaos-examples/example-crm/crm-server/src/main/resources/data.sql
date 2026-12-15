INSERT INTO crm_customer (id, tenant_id, customer_code, name, mobile, level, status, version, created_by, created_at, updated_by, updated_at, deleted)
VALUES (1001, 'tenant-a', 'CUST-INIT-001', '李四', '13900139000', 'VIP', 'ACTIVE', 0, 'system', CURRENT_TIMESTAMP, 'system', CURRENT_TIMESTAMP, 0);

INSERT INTO crm_points_ledger (id, tenant_id, customer_id, delta_points, reason, ref_biz_no, created_by, created_at, updated_by, updated_at, deleted)
VALUES (2001, 'tenant-a', 1001, 200, 'NEW_CUSTOMER_WELCOME', 'REG-CUST-INIT-001', 'system', CURRENT_TIMESTAMP, 'system', CURRENT_TIMESTAMP, 0);

-- ------------------------- info -------------------------
-- @@ver: 1_000_001
-- @@info: 增加菜单：全部文档
-- ------------------------- info -------------------------

INSERT INTO "base_rbac_menu" (
  "id", "parent_id", "name", "sort", "level", "icon", "status", "link_type", "link_url",
  "crt_time", "crt_user", "crt_name", "crt_host", "upd_time", "upd_user", "upd_name", "upd_host", "deleted"
) VALUES (28020000, 28000000, '全部文档', 0, 1, 'mdi:book', TRUE, 1, '/admin/dm/doc/all',
          '2024-01-18 10:20:00', '1', '超级管理员', '127.0.0.1', NULL, NULL, NULL, NULL, FALSE)
ON CONFLICT ("id") DO NOTHING;

SELECT setval(
    pg_get_serial_sequence('base_rbac_menu', 'id'),
    COALESCE((SELECT MAX("id") FROM "base_rbac_menu"), 1),
    TRUE
);

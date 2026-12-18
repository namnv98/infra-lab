# PostgreSQL prod (Ansible)

Cụm PostgreSQL (PGDG, mặc định bản 18) trên Ubuntu 22.04/24.04 hoặc Debian 12/13: 1 primary + n replica streaming,
pgBackRest (PITR, mã hoá), postgres_exporter, TLS, pg_hba/ufw chặt, tuning theo phần cứng. Chạy lại bao nhiêu lần cũng được.

## Chạy

```bash
ansible-galaxy collection install -r requirements.yml
cp inventories/prod/group_vars/postgres/vault.yml.example inventories/prod/group_vars/postgres/vault.yml
#   điền mật khẩu rồi: ansible-vault encrypt inventories/prod/group_vars/postgres/vault.yml
# sửa inventories/prod/hosts.yml + group_vars/postgres/main.yml (CIDR, DB, S3, pg_cluster_name)
ansible-playbook site.yml --ask-vault-pass --check --diff   # xem trước (khi đã có cụm)
ansible-playbook site.yml --ask-vault-pass
```

Tag: `os install cluster tls config backup primary users replica monitoring firewall verify`
(vd chỉ đổi cấu hình: `--tags config`).

## Trước khi cài (prod)

- Mount đĩa riêng cho `/var/lib/postgresql` (XFS/ext4, `noatime`); tuỳ chọn đĩa riêng cho WAL (`pg_wal_dir`).
- Host chỉ chạy PostgreSQL (role đặt sysctl, huge pages, tắt THP cho cả máy).
- Máy không ra Internet: `pg_apt_repo_url` / `pg_apt_key_url` trỏ sang Nexus apt proxy; Ubuntu mirror phải có `prometheus-postgres-exporter`.
- Backup: dùng `pgbackrest_repo_type: s3` (MinIO). `posix` trên đĩa cùng máy KHÔNG phải backup.
  Cất `pgbackrest_cipher_pass` ở chỗ thứ hai ngoài vault: mất là không restore được.

## Thiết kế

| Mục | Cách làm |
| --- | --- |
| Cluster | `pg_createcluster` (layout Debian), data checksums, locale `C.UTF-8` provider builtin (nâng glibc không hỏng index) |
| Cấu hình | `conf.d/90-ansible.conf` sinh từ biến; tự tính shared_buffers 25% RAM, effective_cache_size 75%, work_mem, parallel theo vCPU. Ghi đè: `pg_parameters`. Không dùng `ALTER SYSTEM` |
| Đổi tham số cần restart | mặc định chỉ cảnh báo; restart chủ động: `-e pg_allow_restart=true --limit <replica>` rồi tới primary |
| Xác thực | scram-sha-256; `postgres` chỉ peer trên socket, bị reject qua mạng; client ngoài bắt buộc TLS (`hostssl`) |
| Role ứng dụng | mỗi DB: `owner` (DDL/migration, sở hữu schema public) + `app_user` (chỉ DML, default privileges tự cấp cho bảng mới); `REVOKE ALL ON DATABASE FROM PUBLIC` |
| Replication | slot vật lý cho từng replica, `max_slot_wal_keep_size` chống đầy đĩa, `hot_standby_feedback`, `wal_log_hints` (pg_rewind). `pg_sync_replication: true` = `ANY 1 (...)` |
| Backup | pgBackRest: full Chủ nhật, diff T2–T7 01:00 (systemd timer trên mọi node, tự bỏ qua trên standby nên theo được failover), WAL async, zstd, aes-256 |
| Giám sát | `prometheus-postgres-exporter` :9187 (role `prometheus`, pg_monitor, peer). Có node_exporter textfile thì ghi metric `pgbackrest_last_success_timestamp_seconds` |
| OS | chrony, swappiness=1, dirty bytes, keepalive, huge pages (shared_buffers ≥ 2GB), tắt THP, chặn unattended-upgrades restart DB |

## Failover (thủ công)

```bash
# 1. Chắc chắn primary cũ đã chết / bị cô lập (tránh 2 primary)
ansible-playbook playbooks/promote.yml -e new_primary=pg-02 -e confirm=yes
# 2. Trỏ app sang primary mới (DNS/VIP/HAProxy)
# 3. Sửa inventory: pg-02 vào pg_primary, pg-01 vào pg_replica
ansible-playbook site.yml
# 4. Khi pg-01 sống lại, biến nó thành replica (XOÁ data trên pg-01):
ansible-playbook site.yml -e pg_replica_reclone=true --limit pg-01
```

Role không tự clone đè node đã là primary: node trong `pg_replica` mà không có `standby.signal` thì dừng lại báo lỗi.

Cần failover **tự động**: bước tiếp theo là Patroni + etcd (3 node) + VIP/HAProxy; role này vẫn dùng được cho phần OS/backup/giám sát.

## Vận hành

```bash
sudo -u postgres pgbackrest --stanza=main info                 # trạng thái backup
sudo -u postgres pgbackrest --stanza=main --type=full backup   # backup tay
# Restore PITR (trên máy đã dừng postgres, data dir trống):
sudo -u postgres pgbackrest --stanza=main --type=time --target="2026-12-18 10:00:00+07" --target-action=promote restore
sudo -u postgres psql -c "select * from pg_stat_replication"  # trên primary
```

Đã test (18/12/2026, Ubuntu 24.04, PG 18.7, 2 VM): cài mới, replica sync, quyền owner/app, chặn superuser/không-TLS/DB khác,
backup + timer, exporter, promote + reclone primary cũ, chạy lại `changed=0`.
Lưu ý: bài test promote chạy khi primary cũ vẫn còn sống (chưa giả lập primary chết).

-- Allow URL and ID values larger than a PostgreSQL btree index entry.
create extension if not exists pgcrypto;
alter table image_check drop constraint image_check_pkey;
create unique index image_check_run_url on image_check (run_id, digest(url, 'sha256'));
alter table offer_item drop constraint offer_item_pkey;
create unique index offer_item_snapshot_id on offer_item (snapshot_id, digest(offer_id, 'sha256'));

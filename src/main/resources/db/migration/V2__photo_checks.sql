alter table feed_source add column photo_cursor text;

create table image_check (
    run_id bigint not null references check_run(id) on delete cascade,
    url text not null,
    result text not null,
    code integer,
    checked_at timestamptz not null,
    detail text,
    primary key (run_id, url)
);

create index check_run_snapshot on check_run (snapshot_id);
create index check_run_baseline on check_run (baseline_id);

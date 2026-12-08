create table feed_source (
    id bigint generated always as identity primary key,
    url text not null,
    demo boolean not null,
    scenario text not null default 'first',
    unique (url, demo)
);

create table snapshot (
    id bigint generated always as identity primary key,
    source_id bigint not null references feed_source (id),
    captured_at timestamptz not null default clock_timestamp()
);
create index snapshot_source_time on snapshot (source_id, captured_at desc);

alter table feed_source
    add column latest_snapshot_id bigint references snapshot (id),
    add column latest_baseline_id bigint references snapshot (id);

create table check_run (
    id bigint generated always as identity primary key,
    source_id bigint not null references feed_source (id),
    started_at timestamptz not null default clock_timestamp(),
    finished_at timestamptz,
    feed_status text not null default 'RUNNING',
    reason text,
    snapshot_id bigint references snapshot (id),
    baseline_id bigint references snapshot (id),
    photo_status text not null default 'NOT_STARTED'
);
create index check_run_source_time on check_run (source_id, id desc);
create unique index check_run_one_active on check_run (source_id) where finished_at is null;

create table offer_item (
    snapshot_id bigint not null references snapshot (id) on delete cascade,
    offer_id text not null,
    title text not null,
    url text not null,
    photos text[] not null,
    primary key (snapshot_id, offer_id)
);

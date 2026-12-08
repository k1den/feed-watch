create table active_feed (
    singleton boolean primary key default true check (singleton),
    configured_url text not null,
    source_id bigint not null references feed_source (id)
);

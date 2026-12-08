alter table feed_source drop constraint feed_source_url_demo_key;
create unique index feed_source_url_mode on feed_source (demo, digest(url, 'sha256'));

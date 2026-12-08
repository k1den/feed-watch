package local.feedwatch;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Repository
class History {
    private final JdbcClient db;
    private final JdbcTemplate jdbc;

    History(JdbcClient db, JdbcTemplate jdbc) {
        this.db = db;
        this.jdbc = jdbc;
    }

    Source source(String url, boolean demo) {
        db.sql("insert into feed_source (url, demo) values (?, ?) on conflict do nothing")
            .params(url, demo).update();
        return db.sql("""
            select id, url, demo, scenario, latest_snapshot_id as latest, latest_baseline_id as baseline,
                   public_photo_hosts
            from feed_source where url = ? and demo = ?
            """).params(url, demo).query(Source.class).single();
    }

    Source source(long id) {
        return db.sql("""
            select id, url, demo, scenario, latest_snapshot_id as latest, latest_baseline_id as baseline,
                   public_photo_hosts
            from feed_source where id = ?
            """).param(id).query(Source.class).single();
    }

    boolean setPublicPhotoHosts(long sourceId, boolean enabled) {
        return db.sql("update feed_source set public_photo_hosts = ? where id = ? and not demo")
            .params(enabled, sourceId).update() == 1;
    }

    Optional<Long> activeSource(String configuredUrl) {
        return db.sql("select source_id from active_feed where configured_url = ?")
            .param(configuredUrl).query(Long.class).optional();
    }

    @Transactional
    long beginActive(long sourceId, String configuredUrl, String scenario) {
        if (scenario != null) {
            db.sql("update feed_source set scenario = ? where id = ? and demo")
                .params(scenario, sourceId).update();
        }
        db.sql("""
            insert into active_feed (configured_url, source_id) values (?, ?)
            on conflict (singleton) do update
            set configured_url = excluded.configured_url, source_id = excluded.source_id
            """).params(configuredUrl, sourceId).update();
        return begin(sourceId);
    }

    long begin(long sourceId) {
        return db.sql("insert into check_run (source_id) values (?) returning id")
            .param(sourceId).query(Long.class).single();
    }

    @Transactional
    long save(long sourceId, long run, Map<String, Offer> offers) {
        Long previous = db.sql("select latest_snapshot_id from feed_source where id = ? for update")
            .param(sourceId).query((rs, row) -> rs.getObject(1, Long.class)).optional().orElse(null);
        long snapshot = db.sql("insert into snapshot (source_id) values (?) returning id")
            .param(sourceId).query(Long.class).single();
        jdbc.batchUpdate("""
            insert into offer_item (snapshot_id, offer_id, title, url, photos) values (?, ?, ?, ?, ?)
            """, offers.values(), 500, (statement, offer) -> {
                statement.setLong(1, snapshot);
                statement.setString(2, offer.id());
                statement.setString(3, offer.title());
                statement.setString(4, offer.url());
                statement.setArray(5, statement.getConnection().createArrayOf("text", offer.photos().toArray(String[]::new)));
            });
        db.sql("update check_run set feed_status = 'OK', snapshot_id = ?, baseline_id = ?, photo_status = 'RUNNING' where id = ?")
            .param(snapshot).param(previous).param(run).update();
        db.sql("update feed_source set latest_snapshot_id = ?, latest_baseline_id = ? where id = ?")
            .param(snapshot).param(previous).param(sourceId).update();
        return snapshot;
    }

    void finish(long run, FeedStatus status, String reason) {
        db.sql("""
            update check_run set finished_at = clock_timestamp(), feed_status = ?, reason = ? where id = ?
            """).param(status.name()).param(reason).param(run).update();
    }

    void photo(long run, ImageCheck result) {
        db.sql("insert into image_check (run_id, url, result, code, checked_at, detail) values (?, ?, ?, ?, ?, ?)")
            .param(run).param(result.url()).param(result.result().name()).param(result.code())
            .param(result.checkedAt()).param(result.detail()).update();
    }

    PhotoCounts photoCounts(long run) {
        return db.sql("""
            select count(*) filter (where result <> 'NOT_CHECKED') as checked,
                   count(*) filter (where result = 'NOT_CHECKED') as skipped
            from image_check where run_id = ?
            """).param(run).query(PhotoCounts.class).single();
    }

    List<ImageCheck> photoIssues(long run) {
        return db.sql("""
            select url, result, code, checked_at, detail from image_check
            where run_id = ? and result <> 'AVAILABLE'
            order by (result = 'NOT_CHECKED'), url limit 15
            """).param(run).query(ImageCheck.class).list();
    }

    void finishPhotos(long run, PhotoStatus outcome, String reason) {
        db.sql("update check_run set finished_at = clock_timestamp(), photo_status = ?, reason = ? where id = ?")
            .param(outcome.name()).param(reason).param(run).update();
    }

    void interruptUnfinished() {
        db.sql("""
            update check_run set finished_at = clock_timestamp(),
                reason = 'Проверка прервана перезапуском приложения.',
                feed_status = case when feed_status = 'OK' then 'OK' else 'INTERRUPTED' end,
                photo_status = case when feed_status = 'OK' then 'INTERRUPTED' else photo_status end
            where finished_at is null
            """).update();
    }

    @Transactional
    void prune(long sourceId) {
        db.sql("""
            delete from check_run where id in (
                select id from check_run where source_id = ? and finished_at is not null
                order by id desc offset 30
            )
            """).param(sourceId).update();
        db.sql("""
            delete from snapshot s where s.source_id = ?
            and not exists (select 1 from check_run r where s.id in (r.snapshot_id, r.baseline_id))
            and not exists (select 1 from feed_source f where s.id in (f.latest_snapshot_id, f.latest_baseline_id))
            """).param(sourceId).update();
    }

    List<Run> runs(long sourceId) {
        return db.sql("""
            select id, started_at as started, finished_at as finished, feed_status as status, reason,
                   snapshot_id, baseline_id, photo_status
            from check_run where source_id = ? order by id desc
            """).param(sourceId).query(Run.class).list();
    }

    Snapshot snapshot(Long id) {
        if (id == null) {
            return null;
        }
        var time = db.sql("select captured_at from snapshot where id = ?")
            .param(id).query(OffsetDateTime.class).single();
        var offers = new LinkedHashMap<String, Offer>();
        db.sql("select offer_id, title, url, photos from offer_item where snapshot_id = ? order by offer_id")
            .param(id).query((rs, row) -> new Offer(rs.getString(1), rs.getString(2), rs.getString(3),
                List.of((String[]) rs.getArray(4).getArray()))).list()
            .forEach(offer -> offers.put(offer.id(), offer));
        return new Snapshot(id, time, offers);
    }
}

package io.dispatch.engine;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Repository
public class WorkerStore {
    private final JdbcTemplate db;

    public WorkerStore(JdbcTemplate db) { this.db = db; }

    @Transactional
    public void heartbeat(UUID worker, String host, int concurrency, int available, String status) {
        int changed = db.update("""
                insert into workers(id,host,concurrency,available,status) values (?,?,?,?,?)
                on conflict(id) do update set heartbeat_at=now(),available=excluded.available,status=excluded.status
                where workers.status <> 'OFFLINE'
                  and (workers.status <> 'DRAINING' or excluded.status <> 'ACTIVE')
                """, worker, host, concurrency, available, status);
        if (changed == 0) return;
        db.update("""
                insert into worker_heartbeats(worker_id,minute,available) values (?,date_trunc('minute',now()),?)
                on conflict(worker_id,minute) do update set available=excluded.available
                """, worker, available);
    }
}

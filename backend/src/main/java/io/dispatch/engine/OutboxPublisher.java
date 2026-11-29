package io.dispatch.engine;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
public class OutboxPublisher {
    private final JdbcTemplate db;
    private final RedisDelivery delivery;

    public OutboxPublisher(JdbcTemplate db, RedisDelivery delivery) {
        this.db = db;
        this.delivery = delivery;
    }

    private record Pending(long id, UUID job, long revision) {}

    @Transactional(timeout = 10)
    public int publish() {
        var pending = db.query("""
                select id,job_id,revision from outbox where published_at is null
                order by id limit 32 for update skip locked
                """, (row, index) -> new Pending(row.getLong(1), row.getObject(2, UUID.class), row.getLong(3)));
        for (Pending record : pending) {
            delivery.publish(record.job, record.revision);
            db.update("update outbox set published_at=clock_timestamp() where id=?", record.id);
        }
        return pending.size();
    }
}

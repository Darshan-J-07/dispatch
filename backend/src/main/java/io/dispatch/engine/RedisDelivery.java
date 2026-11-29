package io.dispatch.engine;

import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
public class RedisDelivery {
    private static final String STREAM = "dispatch:jobs:v1";
    private static final String GROUP = "dispatch-workers";
    private static final List<String> KEYS = List.of(STREAM);
    private static final DefaultRedisScript<Long> GROUP_SCRIPT = new DefaultRedisScript<>("""
            local answer = redis.pcall('XGROUP', 'CREATE', KEYS[1], ARGV[1], '0', 'MKSTREAM')
            if type(answer) == 'table' and answer.err and not string.find(answer.err, 'BUSYGROUP', 1, true) then
                return redis.error_reply(answer.err)
            end
            return 1
            """, Long.class);
    private static final DefaultRedisScript<String> ADD = new DefaultRedisScript<>("""
            return redis.call('XADD', KEYS[1], 'MAXLEN', '~', '20000', '*', 'job', ARGV[1], 'revision', ARGV[2])
            """, String.class);
    private static final DefaultRedisScript<Long> ACK = new DefaultRedisScript<>("""
            local acknowledged = redis.call('XACK', KEYS[1], ARGV[1], ARGV[2])
            if acknowledged > 0 then redis.call('XDEL', KEYS[1], ARGV[2]) end
            return acknowledged
            """, Long.class);
    private static final DefaultRedisScript<Long> PRUNE = new DefaultRedisScript<>("""
            local consumers = redis.pcall('XINFO', 'CONSUMERS', KEYS[1], ARGV[1])
            if consumers.err then
                if string.find(consumers.err, 'NOGROUP', 1, true)
                    or string.find(consumers.err, 'no such key', 1, true) then return 0 end
                return redis.error_reply(consumers.err)
            end
            local removed = 0
            for _, consumer in ipairs(consumers) do
                local fields = {}
                for i = 1, #consumer, 2 do fields[consumer[i]] = consumer[i + 1] end
                if fields.pending == 0 and fields.idle >= tonumber(ARGV[2]) then
                    redis.call('XGROUP', 'DELCONSUMER', KEYS[1], ARGV[1], fields.name)
                    removed = removed + 1
                    if removed >= 32 then break end
                end
            end
            return removed
            """, Long.class);
    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> RECLAIM = new DefaultRedisScript<>("""
            local result = redis.call('XAUTOCLAIM', KEYS[1], ARGV[1], ARGV[2], '30000', ARGV[3], 'COUNT', ARGV[4])
            return {result[1], result[2]}
            """, List.class);

    private final StringRedisTemplate redis;

    public RedisDelivery(StringRedisTemplate redis) { this.redis = redis; }

    public record Message(String streamId, UUID job, long revision) {}
    public record Reclaimed(String cursor, List<Message> messages) {}

    public void ensureGroup() { redis.execute(GROUP_SCRIPT, KEYS, GROUP); }

    public String publish(UUID job, long revision) {
        String id = redis.execute(ADD, KEYS, job.toString(), Long.toString(revision));
        if (id == null) throw new IllegalStateException("Redis did not return a stream record id");
        return id;
    }

    public void ack(String id) { redis.execute(ACK, KEYS, GROUP, id); }

    long pruneConsumers(Duration idle) {
        return redis.execute(PRUNE, KEYS, GROUP, Long.toString(idle.toMillis()));
    }

    @SuppressWarnings("unchecked")
    public List<Message> read(UUID worker, int count) {
        StreamOperations<String, String, String> stream = redis.opsForStream();
        var records = stream.read(Consumer.from(GROUP, worker.toString()), StreamReadOptions.empty().count(count),
                StreamOffset.create(STREAM, ReadOffset.lastConsumed()));
        var messages = new ArrayList<Message>();
        if (records != null) {
            for (var record : records) messages.add(message(record.getId().getValue(), record.getValue()));
        }
        return messages;
    }

    public Reclaimed reclaim(UUID worker, String cursor, int count) {
        List<?> result = redis.execute(RECLAIM, KEYS, GROUP, worker.toString(), cursor, Integer.toString(count));
        if (result == null) return new Reclaimed("0-0", List.of());
        var messages = new ArrayList<Message>();
        for (Object item : (List<?>) result.get(1)) {
            var entry = (List<?>) item;
            var fields = (List<?>) entry.get(1);
            Map<String, String> data = new HashMap<>();
            for (int i = 0; i < fields.size(); i += 2) data.put((String) fields.get(i), (String) fields.get(i + 1));
            messages.add(message((String) entry.get(0), data));
        }
        return new Reclaimed((String) result.get(0), messages);
    }

    private Message message(String id, Map<String, String> data) {
        try {
            String value = data.get("job");
            UUID job = UUID.fromString(value);
            long revision = Long.parseLong(data.get("revision"));
            if (!job.toString().equalsIgnoreCase(value) || revision < 1) throw new IllegalArgumentException("Invalid delivery");
            return new Message(id, job, revision);
        } catch (IllegalArgumentException | NullPointerException e) {
            // A malformed transport record cannot refer to a supported durable attempt.
            ack(id);
            return new Message(id, null, 0);
        }
    }
}

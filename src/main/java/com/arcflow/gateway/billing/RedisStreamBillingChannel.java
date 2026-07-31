package com.arcflow.gateway.billing;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.StreamOperations;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Redis Stream 账单通道（分布式）：XADD 发布，consumer group + XACK 消费，
 * 未 ACK 的事件留在 pending 列表可重投——完整 MQ 可靠投递语义，消费幂等由账本 requestId 兜底。
 */
public class RedisStreamBillingChannel implements BillingChannel {

    private static final Logger log = LoggerFactory.getLogger(RedisStreamBillingChannel.class);
    private static final String STREAM = "gw:billing:stream";
    private static final String GROUP = "billing-group";
    private static final String CONSUMER = "gateway-1";

    private final StringRedisTemplate redis;
    private final BillingLedger ledger;
    private final ObjectMapper mapper;
    private volatile boolean running = true;

    public RedisStreamBillingChannel(StringRedisTemplate redis, BillingLedger ledger, ObjectMapper mapper) {
        this.redis = redis;
        this.ledger = ledger;
        this.mapper = mapper;
        ensureGroup();
        Thread.ofVirtual().name("billing-stream-consumer").start(this::consumeLoop);
    }

    @Override
    public void publish(UsageEvent event) {
        try {
            String payload = mapper.writeValueAsString(event);
            redis.opsForStream().add(StreamRecords.newRecord().in(STREAM).ofMap(Map.of("payload", payload)));
        } catch (Exception e) {
            log.error("账单事件发布到 Redis Stream 失败 requestId={}（对账任务会兜底抓回）", event.requestId(), e);
        }
    }

    @Override
    public String transportName() {
        return "redis-stream";
    }

    @Override
    public long pending() {
        try {
            return redis.opsForStream().pending(STREAM, GROUP).getTotalPendingMessages();
        } catch (Exception e) {
            return 0;
        }
    }

    private void ensureGroup() {
        try {
            redis.opsForStream().createGroup(STREAM, GROUP);
        } catch (Exception e) {
            // BUSYGROUP：组已存在，属正常情况
            log.debug("consumer group 已存在: {}", e.getMessage());
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void consumeLoop() {
        StreamOperations<String, Object, Object> ops = redis.opsForStream();
        while (running) {
            try {
                List<MapRecord<String, Object, Object>> records = ops.read(
                        Consumer.from(GROUP, CONSUMER),
                        org.springframework.data.redis.connection.stream.StreamReadOptions.empty()
                                .count(10).block(Duration.ofSeconds(1)),
                        StreamOffset.create(STREAM, ReadOffset.lastConsumed()));
                if (records == null) {
                    continue;
                }
                for (MapRecord<String, Object, Object> record : records) {
                    String payload = String.valueOf(record.getValue().get("payload"));
                    ledger.apply(mapper.readValue(payload, UsageEvent.class));
                    ops.acknowledge(STREAM, GROUP, record.getId());
                }
            } catch (Exception e) {
                log.error("Redis Stream 消费异常，1s 后继续", e);
                ensureGroup();   // stream 首条消息前 group 可能未建成（NOGROUP），此处兜底重建
                sleepQuietly();
            }
        }
    }

    private void sleepQuietly() {
        try {
            Thread.sleep(1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public void shutdown() {
        running = false;
    }
}

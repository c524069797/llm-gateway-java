package com.arcflow.gateway.billing;

/**
 * 账单事件通道抽象。默认进程内队列；Redis 可达且 transport=redis-stream 时用 Redis Stream
 * （consumer group + ACK，完整 MQ 语义）。量级上去或需要复杂路由再迁 RabbitMQ，适配点只在这里。
 */
public interface BillingChannel {

    void publish(UsageEvent event);

    String transportName();

    /** 已发布未落账的事件数（近似值，用于演示与对账前等待） */
    long pending();
}

package com.arcflow.gateway.billing;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** 进程内账单通道：阻塞队列 + 守护消费线程，模拟"异步投递 → 消费落账"的 MQ 语义 */
public class InMemoryBillingChannel implements BillingChannel {

    private static final Logger log = LoggerFactory.getLogger(InMemoryBillingChannel.class);

    private final LinkedBlockingQueue<UsageEvent> queue = new LinkedBlockingQueue<>(10_000);
    private final BillingLedger ledger;
    private final Thread consumer;
    private volatile boolean running = true;

    public InMemoryBillingChannel(BillingLedger ledger) {
        this.ledger = ledger;
        this.consumer = Thread.ofVirtual().name("billing-consumer").start(this::consumeLoop);
    }

    @Override
    public void publish(UsageEvent event) {
        if (!queue.offer(event)) {
            log.error("账单队列已满，事件被丢弃 requestId={}（对账任务会兜底抓回）", event.requestId());
        }
    }

    @Override
    public String transportName() {
        return "inmemory";
    }

    @Override
    public long pending() {
        return queue.size();
    }

    private void consumeLoop() {
        while (running) {
            try {
                UsageEvent event = queue.poll(500, TimeUnit.MILLISECONDS);
                if (event != null) {
                    ledger.apply(event);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                log.error("账单消费异常（继续消费下一条）", e);
            }
        }
    }

    public void shutdown() {
        running = false;
        consumer.interrupt();
    }
}

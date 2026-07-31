# ArcFlow LLM Gateway

ArcFlow 企业 Agent 平台的**统一模型接入层**（独立服务）。对业务暴露 OpenAI 兼容接口，网关内完成多供应商路由打分、熔断与透明降级——业务侧改一个 `base_url` 即接入，换模型改配置不改代码。

Java 21（虚拟线程）· Spring Boot 3.5 · Resilience4j · 零数据库 · local 模式零外部依赖

## 一键运行

```bash
./start.sh    # 定位 Java 21 → 构建 → 启动 → 自动冒烟演示完整降级故事线
./stop.sh     # 停止
mvn test      # P0 测试（10 项：路由打分 / 熔断降级 / 接口契约 / 端到端故事线）
```

`start.sh` 无需任何 API key，内置两个 mock 供应商自动演示：

```
健康态 → mock-primary 承接
注入故障 → 客户端全程 200，mock-fallback 透明承接（degraded=true）
第 4 次错误 → 熔断开闸，主选被零成本跳过，备胎转正（degraded=false）
修复 + 冷却 5s → 半开探测，流量回到 mock-primary
```

## 架构

```
                        ┌────────────────────── llm-gateway ──────────────────────┐
 业务方（Python 主后端 /  │  /v1/chat/completions   ┌─ Router 打分 ─┐   ┌ Provider ┐ │
 Java 后端 / 任意应用）──▶│  /v1/models             │ 健康0.5 成本0.3 │──▶│ mock ×2  │ │──▶ 上游
      OpenAI 兼容协议     │  SSE 流式透传            │ 延迟0.2        │   │ openai-  │ │
                        │  X-Gateway-Provider 头   └───────────────┘   │ compat   │ │
                        │        FailoverExecutor（每供应商熔断器 + 降级链）└──────────┘ │
                        └─────────────────────────────────────────────────────────┘
```

- **路由打分**：`score = 健康 0.5 + 成本 0.3 + 延迟 0.2`。健康以熔断器状态为唯一权威（CLOSED=1.0 / HALF_OPEN=0.9 / OPEN=0）；延迟只在有成功样本的供应商间相对比较，无样本取中性值——失败惩罚统一交给熔断器，避免故障供应商被延迟因子饿死。
- **透明降级**：按分序遍历供应商，熔断开闸的 `tryAcquirePermission` 拿不到许可零成本跳过；全链失败才返回 OpenAI 风格 error（502）。
- **流式语义**：控制器线程内同步"开流"，取到**首个 chunk** 才算供应商成功（此前可降级），随后设置响应头、虚拟线程泵送剩余 chunk；流中途断裂不再降级（生成不可复现）。
- **并发模型**：`spring.threads.virtual.enabled=true`，同步阻塞写法承载海量长连接，不引入 WebFlux。

## API

```bash
# 非流式（gw-auto = 网关自动路由）
curl -X POST http://localhost:8090/v1/chat/completions \
  -H 'Content-Type: application/json' \
  -d '{"model":"gw-auto","messages":[{"role":"user","content":"你好"}]}'

# 流式
curl -N -X POST http://localhost:8090/v1/chat/completions \
  -H 'Content-Type: application/json' \
  -d '{"model":"gw-auto","stream":true,"messages":[{"role":"user","content":"你好"}]}'

# 演示辅助
curl -X POST 'http://localhost:8090/admin/mock/mock-primary/fail?on=true'   # 故障注入
curl http://localhost:8090/admin/state                                       # 供应商与熔断状态
```

响应头 `X-Gateway-Provider`（实际承接供应商）、`X-Gateway-Degraded`（本次是否降级）。

## 接入真实上游（可选）

```bash
export GW_UPSTREAM_BASE_URL=https://api.example.com/v1
export GW_UPSTREAM_API_KEY=sk-xxx
export GW_UPSTREAM_MODEL=gpt-4o-mini   # gw-auto 映射到的真实模型
./start.sh
```

Key 只从环境变量读取，不落配置文件。未配置时该供应商自动跳过注册，mock 演示不受影响。

## 路线图

- [x] **阶段一**：OpenAI 兼容接口 + 多供应商路由打分 + 熔断透明降级（本仓库当前状态）
- [ ] **阶段二**：Redis 限流与配额（RPM/TPM 令牌桶、API key 鉴权、配额感知降权）
- [ ] **阶段三**：语义缓存 + MQ 账单对账

设计文档见 `docs/`（需求与实现计划）。

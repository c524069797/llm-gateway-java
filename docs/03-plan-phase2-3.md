# 实现计划：LLM Gateway 阶段二 + 阶段三

> 依据：docs/01-requirement-phase1.md 路线图 ｜ 前置：阶段一已完成（3d6c552）
> 阶段二：Redis 限流配额 + API key 鉴权 ｜ 阶段三：语义缓存 + MQ 账单对账

## 核心设计决策

1. **Redis 是可选依赖**：`RateLimiter` / `BillingChannel` 均为接口，Redis 实现（Lua 令牌桶 / Stream consumer group）完整提供；启动时探测可达性（`gateway.redis.mode: auto|on|off`），不可达自动降级内存实现并告警。`start.sh` 保持零外部依赖一键演示；多实例部署装 Redis 即自动获得分布式语义。
2. **MQ 选 Redis Stream 而非 RabbitMQ**：账单事件量小，Stream 的 XADD / XREADGROUP / XACK / pending 重投是完整 MQ 语义；已有 Redis 依赖不再引新中间件。量级上去或需要复杂路由拓扑再迁 RabbitMQ（适配点只在 BillingChannel 接口）。
3. **计价从 costWeight 推导**（演示价 = costWeight × 0.01 元/千 token），不改 ProviderConfig 结构——阶段一测试零破坏；生产换独立单价表。
4. **流式请求只计 RPM 不计 TPM/账单**：SSE 流 usage 需上游 include_usage 支持，MVP 诚实跳过，文档标注演进。
5. **缓存命中不计 TPM、不进账单**：TPM 与账单保护的是上游成本，缓存命中零上游消耗；RPM 照扣（保护网关自身）。

## 模块

- `auth/`：ApiKeyPrincipal · ApiKeyRegistry（配置驱动）· ApiKeyAuthInterceptor（Bearer 校验 401 → RPM 令牌桶 429+Retry-After → TPM 余量 429）
- `ratelimit/`：RateLimiter 接口 · InMemoryRateLimiter · RedisRateLimiter（Lua：补充+判断+扣减单脚本原子）
- `cache/`：SemanticCache（归一化精确匹配 → bigram 余弦相似 ≥ 阈值，TTL + LRU，`X-Gateway-Cache: hit|miss|bypass`，`X-Gateway-Cache-Bypass` 请求头 + `/admin/cache/clear`）· TextSimilarity
- `billing/`：UsageEvent · BillingChannel（InMemory 队列默认 / RedisStream 可选）· BillingChaos（丢事件注入）· BillingLedger（requestId 幂等）· RequestLogStore（网关侧流水）· UsageRecorder（流水+事件+TPM 三合一记录点）· ReconciliationService（流水 vs 账本：漏账/孤账/补偿重发）
- `api/`：AdminOpsController（cache/clear · billing/report · billing/chaos · reconcile）· ChatCompletionController 接缓存与记账
- `config/`：AuthProperties / CacheProperties / BillingProperties / RedisModeProperties（独立小类，不动 GatewayProperties）· RedisSupportConfig（探测 + bean 选择）· WebConfig

## 演示 key（yml 内置，非真实密钥）

`sk-demo-full`（rpm 120 / tpm 200000）· `sk-demo-limited`（rpm 3 / tpm 300，用于限流演示）

## P0 测试

- ApiKeyAuthRateLimitTest：无 key 401 / 错 key 401 / 正常 200 / limited key 连发触发 429+Retry-After
- RateLimiterContractTest：令牌桶容量与补充、TPM 窗口记账（内存实现，语义与 Redis 版一致）
- SemanticCacheTest：精确命中 / 相似命中与阈值拒绝 / TTL 过期 / LRU 逐出 / bypass
- BillingReconcileTest：请求→事件→账本平；chaos 丢事件→对账抓漏→补偿归平；重复事件幂等
- 阶段一测试适配：带 Authorization 头；E2E 加缓存 bypass 头（聚焦降级链路）；test profile 关缓存

## 风险

- MEDIUM：拦截器与 SseEmitter 异步的响应写入时序——401/429 在 preHandle 直接写回，不进控制器
- MEDIUM：相似缓存误命中干扰故障演示——bypass 头 + 演示脚本故障段显式绕过
- LOW：本机无 Redis——Redis 实现走条件集成测试（可达才跑），内存契约测试兜底语义

# ArcFlow LLM Gateway

ArcFlow 企业 Agent 平台的**统一模型接入层**（独立服务）。对业务暴露 OpenAI 兼容接口，网关内完成多供应商路由打分、熔断透明降级、API key 鉴权、RPM/TPM 限流、语义缓存与账单对账——业务侧改一个 `base_url` 即接入，换模型改配置不改代码。

Java 21（虚拟线程）· Spring Boot 3.5 · Resilience4j · Redis（可选，自动降级）· local 模式零外部依赖

## 一键运行

```bash
./start.sh    # 定位 Java 21 → 构建 → 启动 → 十四步冒烟演示
./stop.sh     # 停止
mvn test      # P0 测试（25 项：路由/降级/契约/鉴权限流/缓存/账单对账）
```

`start.sh` 无需任何真实 API key，演示故事线：

```
①-④ 健康态：主选承接、SSE 流式
⑤-⑨ 熔断降级：注入故障 → 客户端全程 200 备胎透明承接 → 窗口错误率达阈值熔断开闸
      → 备胎转正 → 修复冷却后半开探测回归主选
⑩    鉴权：无 key / 错误 key → 401 OpenAI error
⑪    限流：低额度 key（rpm=3）连发 → 第 4 次 429 + Retry-After
⑫    语义缓存：同问命中 + 相似问法命中（实测 35ms → 2.8ms）
⑬    账单：事件 → 通道 → 账本，按应用/供应商归集成本
⑭    对账兜底：chaos 丢事件 → 对账抓出漏账 → 补偿重发归平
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
- **鉴权与限流**：`/v1/**` 拦截器统一治理——Bearer key 鉴权 → RPM 令牌桶（允许突发，Redis 实现用 Lua 把"补充+判断+扣减"做成单步原子）→ TPM 分钟窗口（事后记账）。单实例内存实现与 Redis 实现语义一致，多实例部署接入 Redis 即得分布式计数。
- **语义缓存**：归一化精确匹配 → 同模型 bigram 余弦相似匹配（≥阈值）→ TTL + LRU 双淘汰。只缓存非流式低温请求；命中不调上游、不计 TPM、不产生账单，RPM 照扣。生产演进：embedding + 向量索引。
- **账单对账（最终一致 + 对账兜底）**：请求流水先落（应入账）→ 事件经通道异步投递（进程内队列 / Redis Stream consumer group + ACK）→ 账本 requestId 唯一约束消费幂等（实入账）→ 对账比对两侧抓漏账/孤账，漏账可补偿重发。通道尽力可靠，对账是最后一道防线。

## API

```bash
# 非流式（gw-auto = 网关自动路由；演示 key 见 application.yml，真实部署外部注入）
curl -X POST http://localhost:8090/v1/chat/completions \
  -H 'Content-Type: application/json' \
  -H 'Authorization: Bearer sk-demo-full' \
  -d '{"model":"gw-auto","messages":[{"role":"user","content":"你好"}]}'

# 流式
curl -N -X POST http://localhost:8090/v1/chat/completions \
  -H 'Content-Type: application/json' \
  -H 'Authorization: Bearer sk-demo-full' \
  -d '{"model":"gw-auto","stream":true,"messages":[{"role":"user","content":"你好"}]}'

# 运维与演示端点（内网，不鉴权）
curl -X POST 'http://localhost:8090/admin/mock/mock-primary/fail?on=true'   # 供应商故障注入
curl http://localhost:8090/admin/state                                       # 供应商与熔断状态
curl http://localhost:8090/admin/cache/stats                                 # 缓存命中统计
curl -X POST http://localhost:8090/admin/cache/clear                         # 清缓存
curl http://localhost:8090/admin/billing/report                              # 账单报表
curl -X POST 'http://localhost:8090/admin/billing/chaos?drop=1'              # 丢事件注入
curl -X POST 'http://localhost:8090/admin/reconcile?compensate=true'         # 对账（可补偿）
```

响应头：`X-Gateway-Provider`（实际供应商）· `X-Gateway-Degraded`（是否降级）· `X-Gateway-Cache`（hit/miss/bypass）· `X-Gateway-Request-Id`（对账追踪）。请求头 `X-Gateway-Cache-Bypass: true` 可绕过缓存。

## 接入真实上游（可选）

```bash
export GW_UPSTREAM_BASE_URL=https://api.example.com/v1
export GW_UPSTREAM_API_KEY=sk-xxx
export GW_UPSTREAM_MODEL=gpt-4o-mini   # gw-auto 映射到的真实模型
./start.sh
```

Key 只从环境变量读取，不落配置文件。未配置时该供应商自动跳过注册，mock 演示不受影响。

## 路线图

- [x] **阶段一**：OpenAI 兼容接口 + 多供应商路由打分 + 熔断透明降级
- [x] **阶段二**：API key 鉴权 + RPM/TPM 限流（内存 / Redis Lua 双实现，自动降级）
- [x] **阶段三**：语义缓存（精确 + 相似匹配）+ 账单事件通道与对账兜底（进程内 / Redis Stream）
- [ ] 演进方向：embedding 语义缓存 + 向量索引、TPM 预扣回冲、流式 usage 计费（include_usage）、Micrometer 指标面板、多实例部署

## Redis（可选）

未安装 Redis 时自动降级：内存限流（单实例语义等价）+ 进程内账单通道，一键演示不受影响。安装后自动升级为分布式：

```bash
brew install redis && brew services start redis
# application.yml: gateway.billing.transport: redis-stream（限流自动切换，无需配置）
./start.sh
```

`gateway.redis.mode`: `auto`（默认，探测降级）| `on`（强依赖）| `off`（强制内存）。

设计文档见 `docs/`（需求与两份实现计划）。

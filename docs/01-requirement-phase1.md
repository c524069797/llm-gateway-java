# 需求文档：LLM Gateway 第一阶段（P0 MVP）

> 定位：ArcFlow 平台的统一模型接入层（独立服务）。对业务暴露 OpenAI 兼容接口，网关内做多供应商路由与熔断降级，业务侧改一个 base_url 接入。
> 本阶段目标：核心故事成立——"主供应商故障 → 熔断 → 透明降级"零外部依赖可演示。
> 日期：2026-08-01 ｜ 流程：/requirement 产出，交棒 /plan

## Overview

新建 Java 服务 `llm-gateway-java`（Java 21 虚拟线程 + Spring Boot 3.5 + Resilience4j），实现 OpenAI 兼容接口 + 多供应商路由打分 + 供应商级熔断降级。local profile 内置两个 mock 供应商（一个正常、一个可注入故障），不配任何 API key 即可一键演示完整降级故事线；真实 OpenAI 兼容上游经环境变量可选接入。

## 功能需求

### P0 - Must Have

1. **OpenAI 兼容 API**
   - `POST /v1/chat/completions`：非流式（JSON）+ 流式（`"stream": true` → SSE，`data: {...}` 块，`data: [DONE]` 结尾）
   - `GET /v1/models`：聚合各供应商可用模型
   - 验收（非流式）：Given 网关以 local profile 运行，When POST `/v1/chat/completions`（model=`gw-auto`），Then 返回 200，body 含 `choices[0].message.content` / `model` / `usage`，结构与 OpenAI 一致
   - 验收（流式）：Given 同上，When 请求带 `stream:true`，Then Content-Type 为 `text/event-stream`，收到 ≥2 个 `data:` 块且以 `data: [DONE]` 结束

2. **供应商适配 SPI**
   - `LlmProvider` 接口：非流式调用 / 流式调用 / 健康探测；供应商清单与成本权重由 `application.yml` 配置驱动
   - 两个实现：`MockProvider`（local 演示）、`OpenAiCompatProvider`（真实上游，仅当环境变量提供 base_url + api_key 时注册）
   - 验收：Given local profile 且无任何 API key，When 启动，Then 注册 mock-primary / mock-fallback 两个供应商，`/v1/models` 可见其模型

3. **路由打分选主**
   - 每请求打分：健康 0.5 + 成本 0.3 + 近期延迟 0.2（内存滑动统计），最高分为主选，其余按分构成降级链
   - 验收：Given 两个健康供应商成本权重不同，When 发起请求，Then 路由到高分者，响应头 `X-Gateway-Provider` 标识实际供应商

4. **供应商级熔断 + 透明降级**
   - Resilience4j CircuitBreaker 每供应商一实例（错误率阈值 50%、最小样本 4、冷却后半开探测）
   - 主选失败/熔断开闸 → 自动降级到降级链下一位，客户端无感知拿正常响应；全链失败 → OpenAI 风格 error JSON（HTTP 502）
   - 验收：Given mock-primary 注入故障，When 连续 ≥4 次请求，Then 熔断开闸，后续请求由 mock-fallback 响应（客户端始终 200）；关闭故障并过冷却期后流量回到主选

5. **Mock 故障注入**
   - `POST /admin/mock/{provider}/fail?on=true|false` 运行时切换 mock 故障状态，支撑演示脚本与 E2E 测试
   - 验收：Given 服务运行，When 开启故障注入，Then 该 mock 供应商后续调用返回 5xx

6. **一键运行脚本 `start.sh`（附 `stop.sh`）**
   - 流程：检测 Java 21（缺失给提示）→ Maven Wrapper 构建 → 后台启动 local profile → 等 health ready → 自动冒烟：health / models / 非流式 chat / 流式 chat / 故障注入 → 熔断 → 降级演示（逐步打印实际供应商）→ 输出访问方式与停止命令
   - 验收：Given 全新目录 + 本机 Java 21，When `./start.sh`，Then 冒烟全绿并打印出"主选 mock-primary → 注入故障 → 降级 mock-fallback"的演示输出，全程零外部依赖零 API key

7. **P0 测试集（仅此范围）**
   - 路由打分选主与降级链排序（单测）
   - 熔断开闸后切换供应商（集成）
   - `/v1/chat/completions` 非流式 + 流式契约断言（MockMvc）
   - 故障注入 → 降级端到端（完整上下文）
   - 验收：`mvn test` 全绿

### P1 - Should Have（顺手做，不阻塞）

1. 请求日志：每请求记录供应商、耗时、是否降级；`/actuator/health` 探针
2. 上游错误统一映射为 OpenAI error JSON（`error.message/type/code`）

### P2 - Nice to Have（记录，不做）

- 会话亲和、TPM 预扣、Micrometer 指标、管理 UI

## 非功能需求

- **性能**：mock 链路网关自身开销 < 20ms；SSE 逐块透传不缓冲全量
- **并发模型**：`spring.threads.virtual.enabled=true`，同步阻塞编码风格
- **安全**：真实供应商 key 只从环境变量读，不写 yml、不进 git；`.gitignore` 排除 `.env`
- **可运维**：单 jar，local profile 零外部依赖

## 边界与约束

- **明确不做（后续阶段）**：Redis 限流与配额、网关自身 API key 鉴权（阶段二与限流一起做，本阶段内网演示定位）；语义缓存、MQ 账单对账（阶段三）
- **技术约束**：Java 21 + Spring Boot 3.5 + Spring MVC（不用 WebFlux）+ Maven Wrapper + Resilience4j；无数据库、无 Redis
- **依赖**：无必选外部系统；可选 OpenAI 兼容真实上游（环境变量 `GW_UPSTREAM_BASE_URL` / `GW_UPSTREAM_API_KEY`）

## Open Questions（已按默认定，有异议提出）

- 包名 `com.arcflow.gateway`，工程名 `llm-gateway-java`——README 定位"ArcFlow 平台统一模型接入层"，与面试素材口径闭环
- git：本地 init + 中文提交信息；**推 GitHub 远端等主人单独确认**（外发动作不自动做）

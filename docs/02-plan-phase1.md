# 实现计划：LLM Gateway 第一阶段（P0 MVP）

> 依据：docs/01-requirement-phase1.md ｜ 设计参考：ArcFlow 面试素材 13 号文档第二部分
> 复杂度评估：MEDIUM ｜ 产出：可运行服务 + 一键脚本 + P0 测试

## 需求重述

OpenAI 兼容网关：`/v1/chat/completions`（非流式 + SSE）+ `/v1/models`；多供应商路由打分选主；供应商级熔断 + 对客户端透明的降级；local profile 双 mock 供应商零依赖演示"主选故障 → 熔断 → 降级 → 恢复"完整故事线；一键脚本自动冒烟演示；仅 P0 测试。

## 技术设计

### 技术栈

Java 21（虚拟线程 `spring.threads.virtual.enabled=true`）+ Spring Boot 3.5.14（与 backend-java 同版本，本地 Maven 缓存可复用）+ Spring MVC + Resilience4j **核心库**（`resilience4j-circuitbreaker`，手动装配不用注解/AOP——参数配置收在 `gateway.circuit-breaker.*` 自有属性下，装配逻辑显式可讲）+ Jackson 全局 SNAKE_CASE（对齐 OpenAI 字段风格）。无数据库、无 Redis、无 Lombok。

### 包结构（com.arcflow.gateway）

```
api/        ChatCompletionController · ModelsController · AdminMockController · GlobalExceptionHandler
model/      OpenAI 兼容 DTO（全部 record）：请求/响应/chunk/usage/models/error
provider/   LlmProvider(SPI) · ProviderRegistry · MockProvider · OpenAiCompatProvider · ProviderException
routing/    Router(打分排序) · ProviderStats(内存延迟统计)
resilience/ CircuitBreakerManager · FailoverExecutor
config/     GatewayProperties(@ConfigurationProperties) · AppConfig
```

### 核心接口签名

```java
public interface LlmProvider {
    String name();
    List<String> models();
    double costWeight();                                   // 越高越贵
    ChatCompletionResponse complete(ChatCompletionRequest req);
    Iterator<ChatCompletionChunk> stream(ChatCompletionRequest req);  // 拉模式，取首块即"已承诺"
}
```

**打分公式**：`score = 健康 0.5 + 成本 0.3 + 延迟 0.2`
- 健康以熔断器状态为唯一权威：CLOSED=1.0，HALF_OPEN=0.9（略降但仍高于备胎，保证半开探测流量能进来），OPEN=0
- 成本 = 1 − costWeight；延迟 = min(各供应商近期均值)/自身均值（内存滑动窗口，仅作延迟因子，不掺健康——健康、延迟两个信号源分离，避免恢复期饥饿）

**降级执行器（FailoverExecutor）**：按 Router 排序遍历供应商，`cb.tryAcquirePermission()` 拿不到直接跳过（熔断开闸零成本跳过）；调用成功 `onSuccess`、失败 `onError` 并试下一位；全链失败抛 `GatewayUpstreamException` → 502 OpenAI error JSON。响应头 `X-Gateway-Provider`（实际供应商）+ `X-Gateway-Degraded`（是否降级）。

**SSE 流式与降级语义**（面试弹药点）：控制器线程内同步"开流"——取到**首个 chunk** 才算供应商成功，此前任何失败都可透明降级到下一位；首块到手后设置响应头返回 SseEmitter，虚拟线程泵送剩余 chunk + `data: [DONE]`；**流中途断裂不再降级**（生成不可复现），报 error 事件。

**Mock 供应商**：配置驱动（名称/模型/成本权重/基础延迟），`AtomicBoolean` 故障开关（`POST /admin/mock/{name}/fail?on=`），故障时抛 5xx 语义异常；正常时生成 4 个 chunk 模拟打字机。`GET /admin/state` 暴露各供应商熔断状态供演示打印。

**真实上游（OpenAiCompatProvider）**：仅当 `GW_UPSTREAM_BASE_URL`/`GW_UPSTREAM_API_KEY` 均存在才注册；非流式走 RestClient，流式走 JDK HttpClient `BodyHandlers.ofLines()` 惰性解析 `data:` 行。

### 熔断参数（默认 / 演示友好）

滑动窗口 8、最小样本 4、错误率阈值 50%、开闸冷却 5s、半开放行 2；熔断 OPEN→CLOSED 转换时清空该供应商延迟统计（视为重新观察）。测试 profile 冷却缩短为 1s 保证 E2E 快而稳。

### application.yml 供应商配置

mock-primary（cost 0.2 / 延迟 30ms，正常时必然主选）、mock-fallback（cost 0.5 / 延迟 60ms）、upstream（cost 0.8，环境变量存在才生效）。端口 **8090**（避开 backend-java 的 8080）。

### 一键脚本 start.sh

检测 Java 21（`/usr/libexec/java_home -v 21`，缺失给安装提示）→ mvnw/mvn 构建 → 后台启动（PID 落 `.gateway.pid`，日志 `logs/gateway.log`）→ 轮询 health 就绪 → 自动冒烟九步：health / models / 非流式 chat（打印供应商头）/ 流式 chat / 注入 primary 故障 / 连发 5 请求展示"客户端全程 200 但供应商切到 fallback"/ 打印熔断状态 OPEN / 关故障等 6s 再请求展示回到 primary / 汇总。`stop.sh` 停服。

## 实现任务（依赖序）

1. 脚手架：pom.xml + Application + application.yml + .gitignore + git init
2. model 包：OpenAI 兼容 DTO（record × 9）
3. provider：SPI + ProviderException + MockProvider（含故障开关与 chunk 生成）
4. config + ProviderRegistry（配置驱动装配，upstream 条件注册）
5. routing：ProviderStats + Router
6. resilience：CircuitBreakerManager + FailoverExecutor（complete + openStream 首块语义）
7. api：三个 Controller + 全局异常处理（OpenAI error JSON）
8. OpenAiCompatProvider（真实上游，可选路径）
9. P0 测试×4：RouterTest（打分与熔断降序）/ FailoverExecutorTest（切换与开闸跳过）/ ChatApiContractTest（非流式+流式契约）/ FailoverE2ETest（注入→降级→恢复端到端）
10. start.sh / stop.sh / README（架构图 + 演示故事线 + 三阶段路线图）
11. 实跑验证：`mvn test` 全绿 + `./start.sh` 演示全流程走通
12. git 中文提交；回写 Obsidian（13 号文档状态、求职总览 P1 进展）与记忆

## 风险

- MEDIUM：SSE 契约细节（chunk 序列化、[DONE] 纯文本）——用手动序列化 + TEXT_PLAIN 精确控制字节
- MEDIUM：E2E 熔断时序抖动——测试 profile 缩短冷却 + 半开参数，断言状态而非时间
- LOW：依赖下载（parent 3.5.14 已有本地缓存；resilience4j 为小依赖）
- LOW：SseEmitter 与虚拟线程组合（Servlet 异步标准用法）

## 明确不做（守边界）

Redis 限流/配额、网关鉴权（阶段二）；语义缓存、MQ 对账（阶段三）；WebFlux、数据库、管理 UI、Lombok。

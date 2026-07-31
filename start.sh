#!/usr/bin/env bash
# ArcFlow LLM Gateway 一键启动 + 冒烟演示（local 模式，零外部依赖、零真实 API key）
# 演示线：熔断降级（①-⑨）→ 鉴权（⑩）→ 限流（⑪）→ 语义缓存（⑫）→ 账单（⑬）→ 对账兜底（⑭）
set -u
cd "$(cd "$(dirname "$0")" && pwd)"

PORT="${GW_PORT:-8090}"
BASE="http://localhost:${PORT}"
KEY_FULL="sk-demo-full"
KEY_LIMITED="sk-demo-limited"

say()  { printf '\n\033[1;36m== %s ==\033[0m\n' "$1"; }
ok()   { printf '\033[0;32m✔ %s\033[0m\n' "$1"; }
fail() { printf '\033[0;31m✘ %s\033[0m\n' "$1"; exit 1; }

# ---------- 定位 Java 21 ----------
find_java21() {
  local candidates=() jh c
  [ -n "${JAVA_HOME:-}" ] && candidates+=("$JAVA_HOME")
  jh=$(/usr/libexec/java_home -v 21 2>/dev/null) && candidates+=("$jh")
  candidates+=(
    "/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home"
    "/usr/local/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home"
  )
  for c in "${candidates[@]}"; do
    if [ -x "$c/bin/java" ] && "$c/bin/java" -version 2>&1 | grep -q 'version "21'; then
      echo "$c"; return 0
    fi
  done
  return 1
}

JAVA_HOME=$(find_java21) || fail "未找到 Java 21，请安装：brew install openjdk@21"
export JAVA_HOME
ok "Java 21: ${JAVA_HOME}"

# ---------- 构建 ----------
say "构建（跳过测试；跑测试请单独执行 mvn test）"
MVN="mvn"; [ -x ./mvnw ] && MVN="./mvnw"
command -v "$MVN" >/dev/null 2>&1 || fail "未找到 Maven，请安装：brew install maven"
$MVN -q -DskipTests package || fail "构建失败"
JAR=$(ls target/llm-gateway-*.jar | head -1)
ok "构建产物 ${JAR}"

# ---------- 启动 ----------
if [ -f .gateway.pid ] && kill -0 "$(cat .gateway.pid)" 2>/dev/null; then
  say "检测到已有实例，先停止"
  ./stop.sh
fi
mkdir -p logs
say "启动网关（端口 ${PORT}，日志 logs/gateway.log）"
nohup "$JAVA_HOME/bin/java" -jar "$JAR" --server.port="$PORT" > logs/gateway.log 2>&1 &
echo $! > .gateway.pid
for i in $(seq 1 60); do
  curl -sf "$BASE/actuator/health" >/dev/null 2>&1 && break
  [ "$i" = 60 ] && fail "60 秒内未就绪，请查看 logs/gateway.log"
  sleep 1
done
ok "服务就绪 ${BASE}（Redis 未安装时自动降级内存限流/进程内账单通道，见启动日志）"

# ---------- 冒烟辅助 ----------
chat() { # $1=消息内容（带 bypass，绕过缓存聚焦降级链路）
  curl -s -D /tmp/gw_headers.$$ -o /tmp/gw_body.$$ -X POST "$BASE/v1/chat/completions" \
    -H 'Content-Type: application/json' \
    -H "Authorization: Bearer ${KEY_FULL}" \
    -H 'X-Gateway-Cache-Bypass: true' \
    -d "{\"model\":\"gw-auto\",\"messages\":[{\"role\":\"user\",\"content\":\"$1\"}]}"
  local code provider degraded
  code=$(head -1 /tmp/gw_headers.$$ | awk '{print $2}')
  provider=$(grep -i '^x-gateway-provider' /tmp/gw_headers.$$ | tr -d '\r' | awk '{print $2}')
  degraded=$(grep -i '^x-gateway-degraded' /tmp/gw_headers.$$ | tr -d '\r' | awk '{print $2}')
  echo "   HTTP ${code} · provider=${provider} · degraded=${degraded}"
}

chat_cached() { # $1=消息内容（不 bypass，展示缓存命中与耗时）
  local t cache provider
  t=$(curl -s -w '%{time_total}' -D /tmp/gw_headers.$$ -o /tmp/gw_body.$$ -X POST "$BASE/v1/chat/completions" \
    -H 'Content-Type: application/json' \
    -H "Authorization: Bearer ${KEY_FULL}" \
    -d "{\"model\":\"gw-auto\",\"messages\":[{\"role\":\"user\",\"content\":\"$1\"}]}")
  cache=$(grep -i '^x-gateway-cache:' /tmp/gw_headers.$$ | tr -d '\r' | awk '{print $2}')
  provider=$(grep -i '^x-gateway-provider' /tmp/gw_headers.$$ | tr -d '\r' | awk '{print $2}')
  echo "   cache=${cache} · provider=${provider} · 耗时=${t}s"
}

# ---------- ①-④ 基础链路 ----------
say "① 健康检查"
curl -s "$BASE/actuator/health"; echo

say "② 模型列表 /v1/models"
curl -s -H "Authorization: Bearer ${KEY_FULL}" "$BASE/v1/models" | head -c 400; echo

say "③ 非流式对话（健康态应为主选 mock-primary）"
chat "你好，网关"
head -c 280 /tmp/gw_body.$$; echo

say "④ 流式对话（SSE 前 6 行）"
curl -sN -X POST "$BASE/v1/chat/completions" \
  -H 'Content-Type: application/json' -H "Authorization: Bearer ${KEY_FULL}" \
  -d '{"model":"gw-auto","stream":true,"messages":[{"role":"user","content":"流式演示"}]}' | head -6

# ---------- ⑤-⑨ 熔断降级故事线 ----------
say "⑤ 注入主选故障（mock-primary 开始返回 5xx）"
curl -s -X POST "$BASE/admin/mock/mock-primary/fail?on=true"; echo

say "⑥ 连发 5 次请求：客户端全程 200"
for i in 1 2 3 4 5; do printf '%s' "  第${i}次:"; chat "故障演示第${i}次"; done
echo "   → 主选失败后降级承接（degraded=true）；滑动窗口错误率达到 50% 阈值后熔断开闸，备胎直接转正（degraded=false）"

say "⑦ 熔断状态（mock-primary 应为 OPEN）"
curl -s "$BASE/admin/state"; echo

say "⑧ 修复故障，等待 6 秒熔断冷却（open 5s → half-open 自动转换）"
curl -s -X POST "$BASE/admin/mock/mock-primary/fail?on=false" >/dev/null
sleep 6

say "⑨ 恢复验证（半开探测流量应回到 mock-primary）"
chat "恢复演示"

# ---------- ⑩ 鉴权 ----------
say "⑩ API key 鉴权：无 key / 错误 key 均 401"
code=$(curl -s -o /tmp/gw_body.$$ -w '%{http_code}' -X POST "$BASE/v1/chat/completions" \
  -H 'Content-Type: application/json' -d '{"model":"gw-auto","messages":[{"role":"user","content":"无key"}]}')
echo "   无 key   → HTTP ${code} $(cat /tmp/gw_body.$$)"
code=$(curl -s -o /tmp/gw_body.$$ -w '%{http_code}' -X POST "$BASE/v1/chat/completions" \
  -H 'Content-Type: application/json' -H 'Authorization: Bearer sk-wrong' \
  -d '{"model":"gw-auto","messages":[{"role":"user","content":"错key"}]}')
echo "   错误 key → HTTP ${code} $(cat /tmp/gw_body.$$)"

# ---------- ⑪ 限流 ----------
say "⑪ RPM 限流：低额度 key（rpm=3）连发 4 次，第 4 次 429 + Retry-After"
for i in 1 2 3 4; do
  curl -s -D /tmp/gw_headers.$$ -o /tmp/gw_body.$$ -X POST "$BASE/v1/chat/completions" \
    -H 'Content-Type: application/json' -H "Authorization: Bearer ${KEY_LIMITED}" \
    -H 'X-Gateway-Cache-Bypass: true' \
    -d "{\"model\":\"gw-auto\",\"messages\":[{\"role\":\"user\",\"content\":\"限流演示第${i}波\"}]}"
  code=$(head -1 /tmp/gw_headers.$$ | awk '{print $2}')
  retry=$(grep -i '^retry-after' /tmp/gw_headers.$$ | tr -d '\r' | awk '{print $2}')
  echo "   第${i}次 → HTTP ${code}${retry:+ · Retry-After=${retry}s}"
done
cat /tmp/gw_body.$$; echo

# ---------- ⑫ 语义缓存 ----------
say "⑫ 语义缓存：同问两次 + 相似问法（观察 cache 与耗时变化）"
printf '%s' "  首次提问:";   chat_cached "请介绍一下这套网关的熔断降级机制"
printf '%s' "  相同再问:";   chat_cached "请介绍一下这套网关的熔断降级机制"
printf '%s' "  相似问法:";   chat_cached "请介绍下这套网关的熔断降级机制"
echo "   → hit 时不调上游、不计 TPM、不产生账单；RPM 照扣保护网关自身"

# ---------- ⑬ 账单 ----------
say "⑬ 账单报表（事件 → 通道 → 账本，按应用/供应商归集成本）"
sleep 1
curl -s "$BASE/admin/billing/report"; echo

# ---------- ⑭ 对账兜底 ----------
say "⑭ 对账演示：chaos 丢 1 个账单事件 → 对账抓漏 → 补偿归平"
curl -s -X POST "$BASE/admin/billing/chaos?drop=1" >/dev/null
chat "这条请求的账单事件会被丢弃"
sleep 1
echo "  对账（补偿前，应有 1 条漏账 missing）:"
curl -s -X POST "$BASE/admin/reconcile"; echo
echo "  补偿重发（消费端幂等保证重复安全）:"
curl -s -X POST "$BASE/admin/reconcile?compensate=true" >/dev/null
sleep 1
echo "  对账（补偿后，应归平 missing=[]）:"
curl -s -X POST "$BASE/admin/reconcile"; echo

rm -f /tmp/gw_headers.$$ /tmp/gw_body.$$
say "演示完成，服务保持运行"
echo "  接口:     ${BASE}/v1/chat/completions（OpenAI 兼容，Authorization: Bearer ${KEY_FULL}）"
echo "  真实上游:  export GW_UPSTREAM_BASE_URL=... GW_UPSTREAM_API_KEY=... 后重启即自动注册"
echo "  分布式:    安装并启动 Redis 后重启，自动切换 Lua 令牌桶限流 + Redis Stream 账单通道"
echo "  停止服务:  ./stop.sh"

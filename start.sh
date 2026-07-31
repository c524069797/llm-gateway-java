#!/usr/bin/env bash
# ArcFlow LLM Gateway 一键启动 + 冒烟演示（local 模式，零外部依赖、零 API key）
set -u
cd "$(cd "$(dirname "$0")" && pwd)"

PORT="${GW_PORT:-8090}"
BASE="http://localhost:${PORT}"

say()  { printf '\n\033[1;36m== %s ==\033[0m\n' "$1"; }
ok()   { printf '\033[0;32m✔ %s\033[0m\n' "$1"; }
fail() { printf '\033[0;31m✘ %s\033[0m\n' "$1"; exit 1; }

# ---------- ① 定位 Java 21 ----------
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
ok "Java 21: $JAVA_HOME"

# ---------- ② 构建 ----------
say "构建（跳过测试；跑测试请单独执行 mvn test）"
MVN="mvn"; [ -x ./mvnw ] && MVN="./mvnw"
command -v "$MVN" >/dev/null 2>&1 || fail "未找到 Maven，请安装：brew install maven"
$MVN -q -DskipTests package || fail "构建失败"
JAR=$(ls target/llm-gateway-*.jar | head -1)
ok "构建产物 $JAR"

# ---------- ③ 启动 ----------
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
ok "服务就绪 $BASE"

# ---------- 冒烟辅助 ----------
chat() { # $1=消息内容 → 打印 HTTP 码 / 实际供应商 / 是否降级
  curl -s -D /tmp/gw_headers.$$ -o /tmp/gw_body.$$ -X POST "$BASE/v1/chat/completions" \
    -H 'Content-Type: application/json' \
    -d "{\"model\":\"gw-auto\",\"messages\":[{\"role\":\"user\",\"content\":\"$1\"}]}"
  local code provider degraded
  code=$(head -1 /tmp/gw_headers.$$ | awk '{print $2}')
  provider=$(grep -i '^x-gateway-provider' /tmp/gw_headers.$$ | tr -d '\r' | awk '{print $2}')
  degraded=$(grep -i '^x-gateway-degraded' /tmp/gw_headers.$$ | tr -d '\r' | awk '{print $2}')
  echo "   HTTP $code · provider=$provider · degraded=$degraded"
}

# ---------- ④~⑨ 冒烟演示 ----------
say "① 健康检查"
curl -s "$BASE/actuator/health"; echo

say "② 模型列表 /v1/models"
curl -s "$BASE/v1/models" | head -c 400; echo

say "③ 非流式对话（健康态应为主选 mock-primary）"
chat "你好，网关"
head -c 280 /tmp/gw_body.$$; echo

say "④ 流式对话（SSE 前 6 行）"
curl -sN -X POST "$BASE/v1/chat/completions" -H 'Content-Type: application/json' \
  -d '{"model":"gw-auto","stream":true,"messages":[{"role":"user","content":"流式演示"}]}' | head -6

say "⑤ 注入主选故障（mock-primary 开始返回 5xx）"
curl -s -X POST "$BASE/admin/mock/mock-primary/fail?on=true"; echo

say "⑥ 连发 5 次请求：客户端全程 200"
for i in 1 2 3 4 5; do printf '%s' "  第${i}次:"; chat "故障演示第${i}次"; done
echo "   → 主选失败后降级承接（degraded=true）；滑动窗口错误率达到 50% 阈值后熔断开闸，备胎直接转正（degraded=false）"
echo "   （开闸时机取决于窗口内已有的成功样本：熔断看的是窗口错误率，不是连续失败次数）"

say "⑦ 熔断状态（mock-primary 应为 OPEN）"
curl -s "$BASE/admin/state"; echo

say "⑧ 修复故障，等待 6 秒熔断冷却（open 5s → half-open 自动转换）"
curl -s -X POST "$BASE/admin/mock/mock-primary/fail?on=false" >/dev/null
sleep 6

say "⑨ 恢复验证（半开探测流量应回到 mock-primary）"
chat "恢复演示"

rm -f /tmp/gw_headers.$$ /tmp/gw_body.$$
say "演示完成，服务保持运行"
echo "  接口:     $BASE/v1/chat/completions（OpenAI 兼容，业务侧改 base_url 即接入）"
echo "  真实上游:  export GW_UPSTREAM_BASE_URL=... GW_UPSTREAM_API_KEY=... 后重启即自动注册"
echo "  停止服务:  ./stop.sh"

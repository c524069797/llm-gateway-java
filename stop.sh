#!/usr/bin/env bash
cd "$(cd "$(dirname "$0")" && pwd)"
if [ -f .gateway.pid ] && kill -0 "$(cat .gateway.pid)" 2>/dev/null; then
  PID=$(cat .gateway.pid)
  kill "$PID" && echo "网关已停止 (PID $PID)"
else
  echo "没有运行中的网关实例"
fi
rm -f .gateway.pid

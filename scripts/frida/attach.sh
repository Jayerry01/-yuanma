#!/bin/bash
# 一键附加 Meteor.exe 抓数脚本: ./attach.sh [脚本名，默认 weapon_speed_table.js]
# 前置: 已通过 Wine 启动 Meteor.exe (参见 scripts/wine/start-meteor.sh) 并进入一张地图
set -euo pipefail
DIR="$(cd "$(dirname "$0")" && pwd)"
JS_NAME="${1:-weapon_speed_table.js}"
JS_PATH="$DIR/$JS_NAME"

if [ ! -f "$JS_PATH" ]; then
    echo "找不到 Frida 脚本: $JS_PATH" >&2
    exit 1
fi

PID=$(pgrep -f 'Meteor.exe' | head -1 || true)
if [ -z "$PID" ]; then
    echo "Meteor.exe 未运行 — 请先通过 scripts/wine/start-meteor.sh 启动游戏并进入地图" >&2
    exit 1
fi

# ptrace_scope=1 会让 frida -p 直接失败 (unable to access process)
SCOPE=$(cat /proc/sys/kernel/yama/ptrace_scope 2>/dev/null || echo 0)
if [ "$SCOPE" != "0" ]; then
    echo "kernel.yama.ptrace_scope=$SCOPE, 尝试临时放开 (会弹授权框)..."
    pkexec sysctl -w kernel.yama.ptrace_scope=0 || {
        echo "未授权成功。备选: sudo frida -p $PID -l $JS_PATH" >&2
        exit 1
    }
fi

echo "attach -> Meteor.exe pid=$PID script=$JS_NAME  (Ctrl-D / q 退出)"
echo "若 Wine32 注入失败 (Failed to attach / 内存布局错误) → 用 scripts/frida/gdb_speed_watch.gdb 备选"
exec frida -p "$PID" -l "$JS_PATH" -q

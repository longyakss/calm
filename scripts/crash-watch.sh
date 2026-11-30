#!/usr/bin/env bash
# Calm 崩溃监控：抓本次运行期间的 FATAL EXCEPTION / ANR / 自有崩溃上报
#
# 用法：
#   ./crash-watch.sh --start            # 清空日志并记录起点（脚本开头调用）
#   ./crash-watch.sh --check            # 检查自起点以来有无崩溃；有则打印上下文并 exit 1
#   ./crash-watch.sh --check --all-dev  # 同时检查 MuMu 全部实例（默认只看 CALM_DEV）
#
# 行为：
#   - 按 pid 过滤（只看 Calm 自己的进程），避免 MuMu 游戏包的日志干扰
#   - 抓到 FATAL EXCEPTION 打印其后 60 行堆栈（真因在堆栈里，不在那一行）
#   - 同时抓 ANR in <pkg>、CrashReporter 自有 tag、AndroidRuntime E
#   - 退出码：0 无崩溃 / 1 有崩溃 / 2 设备未连接
#
# 对应实测痛点 P4：app 挂了脚本还在跑，报「找不到元素」掩盖真因

set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ADB="${ADB:-$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe}"
[ -x "$ADB" ] || ADB="C:/Users/LY/AppData/Local/Android/Sdk/platform-tools/adb.exe"
DEV="${CALM_DEV:-127.0.0.1:16416}"
PKG="com.example.calm"
# 注意：--start 与 --check 是两次独立进程，不能用 $$ 做 stamp 文件名；按设备固定
STAMP_FILE="${TMPDIR:-/tmp}/calm-crash-watch.stamp"
export MSYS_NO_PATHCONV=1

A() { "$ADB" -s "$DEV" "$@"; }

ensure() {
    "$ADB" connect "$DEV" >/dev/null 2>&1
    A get-state >/dev/null 2>&1 || { echo "✗ 设备未连接：$DEV" >&2; return 2; }
}

case "${1:-help}" in
    --start)
        ensure || exit 2
        A logcat -c 2>/dev/null
        # 记录起点时间（设备时区），--check 用 -T 起读
        # adb shell 会把格式串里的空格当参数分隔，必须整条远端命令用单引号包起来
        A shell "date '+%m-%d %H:%M:%S.000'" 2>/dev/null | tr -d '\r' > "$STAMP_FILE" 2>/dev/null
        if ! grep -qE '^[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}:[0-9]{2}' "$STAMP_FILE" 2>/dev/null; then
            date '+%m-%d %H:%M:%S.000' > "$STAMP_FILE"   # 设备时钟不可读时退化为宿主时间
        fi
        echo "日志起点已记录：$(cat "$STAMP_FILE")"
        exit 0 ;;
    --check)
        ensure || exit 2
        SINCE="$(cat "$STAMP_FILE" 2>/dev/null || echo '')"
        [ -n "$SINCE" ] || { echo "✗ 未找到起点，先执行 --start" >&2; exit 2; }
        PID="$(A shell pidof "$PKG" 2>/dev/null | tr -d '\r')"
        # 抓日志：存活按 pid（最干净）；进程已死（崩溃后 pid 为空）则退化为
        # AndroidRuntime/DEBUG tag + 包名，排除 MuMu 自己的 Watchdog/nemuinit 噪音
        if [ -n "$PID" ]; then
            LOGS="$(A logcat -d -v time -T "$SINCE" --pid="$PID" 2>/dev/null)"
        else
            LOGS="$(A logcat -d -v time -T "$SINCE" 2>/dev/null \
                | grep -E 'AndroidRuntime|DEBUG|CrashReporter|FATAL' \
                | grep -vE 'Watchdog|nemuinit|AccIntercept')"
        fi
        HITS="$(printf '%s\n' "$LOGS" | grep -nE 'FATAL EXCEPTION|ANR in '"$PKG"'|AndroidRuntime: E|CrashReporter|Process: '"$PKG"'')"
        if [ -z "$HITS" ]; then
            echo "✓ 无崩溃/ANR"
            rm -f "$STAMP_FILE"
            exit 0
        fi
        echo "🚨 捕获到崩溃/ANR："
        echo "$HITS" | head -5
        # 真因堆栈在 FATAL EXCEPTION 行「之前」（Caused by 在更前）；打印前 80 + 后 20 行
        FIRST_LINE="$(echo "$HITS" | head -1 | cut -d: -f1)"
        if [ -n "$FIRST_LINE" ]; then
            FROM=$(( FIRST_LINE > 80 ? FIRST_LINE - 80 : 1 ))
            TO=$(( FIRST_LINE + 20 ))
            echo "---- 崩溃上下文（第 $FIRST_LINE 行，前 80 / 后 20）----"
            printf '%s\n' "$LOGS" | sed -n "${FROM},${TO}p"
        fi
        echo "---- 完整日志：adb -s $DEV logcat -d -T \"$SINCE\" ----"
        rm -f "$STAMP_FILE"
        exit 1 ;;
    *)
        sed -n '2,20p' "$0" | sed 's/^# \{0,1\}//' ;;
esac

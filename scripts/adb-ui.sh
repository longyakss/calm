#!/usr/bin/env bash
# Calm UI 自动化原语（可在 Git Bash / WSL 里直接 source 或独立调用）
#
# 用法：直接执行子命令
#   ./adb-ui.sh tap 500 500
#   ./adb-ui.sh long 223 364          # 长按（MuMu 上 input swipe 同点长按不触发，必须用 motionevent）
#   ./adb-ui.sh swipe 960 1400 960 400 300
#   ./adb-ui.sh text "hello"
#   ./adb-ui.sh key 4                  # 返回键
#   ./adb-ui.sh dump                   # 打印当前界面可点节点：文本 <TAB> 中心x <TAB> 中心y
#   ./adb-ui.sh find "打开方式"         # 打印匹配节点的中心坐标
#   ./adb-ui.sh wait "打开方式" [秒]     # 轮询等待文本出现（默认 15s）
#   ./adb-ui.sh has "打开方式"          # 文本存在返回 0，否则 1
#   ./adb-ui.sh shot out.png           # 截图
#   ./adb-ui.sh start                  # 冷启动 Calm
#   ./adb-ui.sh stop
#
# 设备可用 CALM_DEV 覆盖（默认 MuMu 实例 1: 127.0.0.1:16416）

set -uo pipefail

ADB="${ADB:-$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe}"
[ -x "$ADB" ] || ADB="C:/Users/LY/AppData/Local/Android/Sdk/platform-tools/adb.exe"
DEV="${CALM_DEV:-127.0.0.1:16416}"
PKG="com.example.calm"

# MSYS 会改写 / 开头的路径参数，必须关掉
export MSYS_NO_PATHCONV=1

A() { "$ADB" -s "$DEV" "$@"; }

ensure_device() {
    "$ADB" connect "$DEV" >/dev/null 2>&1
    if ! A get-state >/dev/null 2>&1; then
        echo "✗ 设备未连接：$DEV（确认模拟器已启动）" >&2
        return 1
    fi
}

dump_nodes() {
    # 输出：文本<TAB>x<TAB>y（只含有文本的节点）
    A exec-out uiautomator dump /dev/tty 2>/dev/null \
        | tr -d '\r' \
        | python -c '
import re, sys
x = sys.stdin.read()
for n in re.findall(r"<node[^>]*/?>", x):
    t = re.search(r"text=\"([^\"]*)\"", n)
    b = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", n)
    if not (t and b) or not t.group(1).strip():
        continue
    x1, y1, x2, y2 = map(int, b.groups())
    print("%s\t%d\t%d" % (t.group(1), (x1 + x2) // 2, (y1 + y2) // 2))
'
}

cmd="${1:-help}"; shift || true
ensure_device || exit 1

case "$cmd" in
    tap)     A shell input tap "$1" "$2" ;;
    long)    # MuMu 无触摸设备，swipe 同点长按无效；用 motionevent 分开按/放
             A shell "input motionevent DOWN $1 $2; sleep ${3:-1.2}; input motionevent UP $1 $2" ;;
    swipe)   A shell input swipe "$1" "$2" "$3" "$4" "${5:-300}" ;;
    text)    A shell input text "$1" ;;
    key)     A shell input keyevent "$1" ;;
    dump)    dump_nodes ;;
    find)
        # 以 = 开头表示精确匹配：find "=下载"
        if [ "${1#=}" != "$1" ]; then
            want="${1#=}"
            dump_nodes | awk -F'\t' -v q="$want" '$1 == q {print $2" "$3; exit}'
        else
            dump_nodes | awk -F'\t' -v q="$1" '$1 ~ q {print $2" "$3; exit}'
        fi ;;
    has)
        if dump_nodes | awk -F'\t' -v q="$1" '$1 ~ q {found=1} END {exit !found}'; then
            exit 0
        fi
        exit 1 ;;
    wait)
        want="$1"; timeout="${2:-15}"; i=0
        while [ "$i" -lt "$timeout" ]; do
            if dump_nodes | awk -F'\t' -v q="$want" '$1 ~ q {found=1} END {exit !found}'; then
                exit 0
            fi
            sleep 1; i=$((i + 1))
        done
        echo "✗ 等待超时：$want" >&2
        exit 1 ;;
    shot)    A exec-out screencap -p > "$1" ;;
    start)
        A shell am force-stop "$PKG"
        A shell am start -n "$PKG/.MainActivity" >/dev/null
        sleep 4 ;;
    stop)    A shell am force-stop "$PKG" ;;
    help|*)  sed -n '2,25p' "$0" | sed 's/^# \{0,1\}//' ;;
esac

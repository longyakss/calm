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
#   ./adb-ui.sh tap_text "=下载" [秒]    # 等文本出现后点它（找不到直接退出 1，不会点空坐标）
#   ./adb-ui.sh tap_desc "下一章" [秒]   # 同上，按 content-desc 找（图标按钮）
#   ./adb-ui.sh scroll_to "xx.epub" [N]  # 在列表里向下滑动直到文本出现（最多 N 次，默认 8）
#   ./adb-ui.sh reset                   # 连按返回直到回到浏览器主页（每次脚本开头调用）
#   ./adb-ui.sh eval document.title    # 对当前 WebView 执行 JS，结果写 logcat CalmDebug（debug 构建）
#   ./adb-ui.sh jseval document.title  # 同上，并立即打印返回结果（阻塞等待）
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
    # 列：text <TAB> x <TAB> y <TAB> content-desc（既有 3 列格式兼容，第 4 列供 tap_desc 用）
    A exec-out uiautomator dump /dev/tty 2>/dev/null \
        | tr -d '\r' \
        | python -c '
import re, sys
x = sys.stdin.read()
for n in re.findall(r"<node[^>]*/?>", x):
    t = re.search(r"text=\"([^\"]*)\"", n)
    d = re.search(r"content-desc=\"([^\"]*)\"", n)
    b = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", n)
    if not b:
        continue
    tt = t.group(1) if t else ""
    dd = d.group(1) if d else ""
    if not (tt.strip() or dd.strip()):
        continue
    x1, y1, x2, y2 = map(int, b.groups())
    print("%s\t%d\t%d\t%s" % (tt, (x1 + x2) // 2, (y1 + y2) // 2, dd))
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
    # ---- 以下为加固原语（2026-11-30，对应实测痛点 P1/P2/P3） ----
    tap_text)
        # 等文本出现再点；找不到退出 1 并报错，杜绝「点空坐标当成功能 bug」
        want="$1"; timeout="${2:-10}"; i=0
        while [ "$i" -lt "$timeout" ]; do
            C=$(dump_nodes | awk -F'\t' -v q="$want" '{ if (substr(q,1,1)=="=") { if ($1 == substr(q,2)) {print $2" "$3; exit} } else if ($1 ~ q) {print $2" "$3; exit} }')
            if [ -n "$C" ]; then read -r c1 c2 <<< "$C"; A shell input tap "$c1" "$c2"; exit 0; fi
            sleep 1; i=$((i + 1))
        done
        echo "✗ tap_text：等待超时，未找到「$want」，未执行点击" >&2
        exit 1 ;;
    tap_desc)
        # 按 content-desc 找图标按钮（下一章/返回/关闭 这类无文字按钮）
        want="$1"; timeout="${2:-10}"; i=0
        while [ "$i" -lt "$timeout" ]; do
            C=$(dump_nodes | awk -F'\t' -v q="$want" '$4 == q {print $2" "$3; exit}')
            if [ -n "$C" ]; then read -r c1 c2 <<< "$C"; A shell input tap "$c1" "$c2"; exit 0; fi
            sleep 1; i=$((i + 1))
        done
        echo "✗ tap_desc：等待超时，未找到描述为「$want」的按钮，未执行点击" >&2
        exit 1 ;;
    scroll_to)
        # 列表懒加载：向下滑动直到目标文本出现，最多 N 次（默认 8）
        want="$1"; max="${2:-8}"; i=0
        while [ "$i" -lt "$max" ]; do
            if dump_nodes | awk -F'\t' -v q="$want" '$1 ~ q {found=1} END {exit !found}'; then
                dump_nodes | awk -F'\t' -v q="$want" '$1 ~ q {print $2" "$3; exit}'
                exit 0
            fi
            A shell input swipe 960 900 960 300 200
            sleep 0.8; i=$((i + 1))
        done
        echo "✗ scroll_to：滑动 $max 次仍未出现「$want」" >&2
        exit 1 ;;
    reset)
        # 回到浏览器主页：连按返回直到「搜索或输入网址」可见，最多 8 次；兜底冷启动
        i=0
        while [ "$i" -lt 8 ]; do
            if dump_nodes | awk -F'\t' '$1 ~ /搜索或输入网址/ {found=1} END {exit !found}'; then exit 0; fi
            A shell input keyevent 4
            sleep 0.8; i=$((i + 1))
        done
        # 返回键到顶还不对（如停在弹窗/阅读器）：冷启动兜底
        A shell am force-stop "$PKG"
        A shell am start -n "$PKG/.MainActivity" >/dev/null
        # 首次启动可能弹系统权限对话框：点掉 Allow/允许 再等主页（最多 12 轮）
        i=0
        while [ "$i" -lt 12 ]; do
            if dump_nodes | awk -F'\t' '$1 ~ /搜索或输入网址/ {found=1} END {exit !found}'; then exit 0; fi
            C=$(dump_nodes | awk -F'\t' '$1 ~ /^Allow$|^Allow all$|^允许$|^始终允许$/ {print $2" "$3; exit}')
            if [ -n "$C" ]; then read -r c1 c2 <<< "$C"; A shell input tap "$c1" "$c2"; fi
            sleep 1; i=$((i + 1))
        done
        dump_nodes | awk -F'\t' '$1 ~ /搜索或输入网址/ {found=1} END {exit !found}' ;;
    eval)
        # 对当前 WebView 执行 JS（debug 构建 WebDebugBridge），结果进 logcat CalmDebug
        A shell am broadcast -a com.example.calm.DEBUG_JS --es js "$1" >/dev/null 2>&1 ;;
    jseval)
        # 同上，并立即抓回结果：广播后短暂等待，然后 grep CalmDebug tag 的 result=
        A shell am broadcast -a com.example.calm.DEBUG_JS --es js "$1" >/dev/null 2>&1
        sleep 1
        A logcat -d -s CalmDebug 2>/dev/null | grep -oE 'result=.*$' | tail -1 ;;
    shot)    A exec-out screencap -p > "$1" ;;
    start)
        A shell am force-stop "$PKG"
        A shell am start -n "$PKG/.MainActivity" >/dev/null
        sleep 4 ;;
    stop)    A shell am force-stop "$PKG" ;;
    help|*)  sed -n '2,25p' "$0" | sed 's/^# \{0,1\}//' ;;
esac

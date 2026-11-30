#!/usr/bin/env bash
# Calm UI 回归测试：构建可选 → 安装 → 冷启动 → 关键路径断言
#
# 用法：
#   ./ui-regress.sh              # 只跑 UI 回归（用已安装的包）
#   ./ui-regress.sh --build      # 先 gradlew assembleDebug + install -r
#   ./ui-regress.sh --unit       # 先跑 JVM 单元测试，再跑 UI 回归
#   ./ui-regress.sh --all        # 构建 + 安装 + 单元测试 + UI 回归（全量）
#
# 单元测试：./gradlew :app:testDebugUnitTest        （BookParser 等纯逻辑）
# 设备测试：./gradlew :app:connectedDebugAndroidTest （docx/pptx 解析，需 Android 运行时）
#
# 断言集：
#   1. 冷启动进主页（搜索框可见）
#   2. 下载中心可打开（四个 Tab 可见）
#   3. 文件管理 → 下载目录可进入（文件列表非空）
#   4. 长按文件 (motionevent) 弹出九项操作菜单
#   5. 长按菜单「打开方式」可展开
#   6. 属性对话框可打开并关闭
#   7. 打开 docx 进入 Office 阅读器（顶栏显示文件名）
#
# 退出码：0 全通过；1 有失败

set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
UI="$HERE/adb-ui.sh"
CRASH="$HERE/crash-watch.sh"
ADB="${ADB:-C:/Users/LY/AppData/Local/Android/Sdk/platform-tools/adb.exe}"
DEV="${CALM_DEV:-127.0.0.1:16416}"
PKG="com.example.calm"
APK="$(cd "$HERE/.." && pwd)/app/build/outputs/apk/debug/app-debug.apk"
# 显式转成 Windows 路径(C:/...)：Git Bash 下 adb install 收到的 $APK 会被 MSYS 转成 /c/ 导致 stat 失败
APK="$(cygpath -m "$APK" 2>/dev/null || echo "$APK")"
export MSYS_NO_PATHCONV=1
A() { "$ADB" -s "$DEV" "$@"; }

PASS=0; FAIL=0
ok()   { echo "  ✓ $1"; PASS=$((PASS + 1)); }
bad()  { echo "  ✗ $1"; FAIL=$((FAIL + 1)); }
check_wait() { if "$UI" wait "$1" "${2:-12}" >/dev/null 2>&1; then ok "$3"; else bad "$3（未出现：$1）"; fi; }
check_has()  { if "$UI" has "$1" >/dev/null 2>&1; then ok "$2"; else bad "$2"; fi; }

if [ "${1:-}" = "--build" ]; then
    echo "[构建] assembleDebug"
    (cd "$HERE/.." && ./gradlew :app:assembleDebug -q) || { echo "构建失败"; exit 1; }
    echo "[安装]"
    A install -r "$APK" || exit 1
fi

# 单元测试（纯 JVM，无需设备；失败即中止）
if [ "${1:-}" = "--unit" ] || [ "${1:-}" = "--all" ]; then
    echo "[单元测试] testDebugUnitTest"
    if (cd "$HERE/.." && ./gradlew :app:testDebugUnitTest -q); then
        echo "  ✓ 单元测试通过"
    else
        echo "  ✗ 单元测试失败（见 app/build/reports/tests/testDebugUnitTest）"
        exit 1
    fi
fi

echo "[0] 连接 $DEV"
"$ADB" connect "$DEV" >/dev/null 2>&1
A get-state >/dev/null 2>&1 || { echo "设备未连接"; exit 1; }
"$UI" reset >/dev/null 2>&1 || { echo "无法回到浏览器主页（reset 失败）"; exit 1; }
"$CRASH" --start >/dev/null 2>&1 || echo "  ⚠ 崩溃监控未启动（不影响本次回归，但崩溃不会被捕获）"

echo "[1] 冷启动 → 主页"
"$UI" start
# 兜底：清掉可能残留的覆盖层/子页面
for _ in 1 2 3; do
    "$UI" has "搜索或输入网址" && break
    "$UI" key 4
    sleep 1
done
check_wait "搜索或输入网址" 15 "主页搜索框可见"

# 点击下载中心里的 Tab（文件管理/书架等），并等待期望元素出现；失败则回到下载中心重试一次
open_tab() {
    local tabh="$1" expect="$2" c
    for _ in 1 2; do
        c=$("$UI" find "=$tabh")
        if [ -n "$c" ]; then read -r cx cy <<< "$c"; "$UI" tap "$cx" "$cy"; sleep 1.5; fi
        if "$UI" has "$expect" >/dev/null 2>&1; then return 0; fi
        "$UI" start >/dev/null; sleep 1
        "$UI" tap_desc "更多" 5 >/dev/null || "$UI" tap 960 1031; sleep 1
        tap_text "下载中心" >/dev/null 2>&1 || true
        sleep 1
    done
    return 1
}

echo "[2] 下载中心"
"$UI" tap_desc "更多" 5 >/dev/null || "$UI" tap 960 1031   # 底部「更多」（content-desc 优先，坐标兜底）
sleep 1
# 先直接找，找不到再上滑展开（AVD/MuMu 抽屉展开方式不同，不能无条件先 swipe）
tap_text() {
    local want="$1" tries="${2:-4}" c
    # 取屏幕宽度：AVD 1080 / MuMu 1920，半宽用于 swipe 定位
    local halfw=$("$ADB" -s "$DEV" shell wm size 2>/dev/null | tr -d '\r' | grep -oE '[0-9]+x[0-9]+' | cut -dx -f1 | awk '{print int($1/2)}')
    [ -z "$halfw" ] && halfw=960
    for _ in $(seq 1 "$tries"); do
        c=$("$UI" find "=$want")
        if [ -n "$c" ]; then read -r cx cy <<< "$c"; "$UI" tap "$cx" "$cy"; return 0; fi
        "$UI" swipe "$halfw" 1050 "$halfw" 500 400
        sleep 1
    done
    return 1
}
tap_text "下载中心" || bad "更多抽屉里找不到「下载中心」"
check_wait "下载中" 12 "下载中心打开（Tab 可见）"

echo "[3] 文件管理 → 下载目录"
# 全盘存储权限：用 appops 预授权（幂等），避免每次回归都被权限弹窗挡住
A shell cmd appops set "$PKG" MANAGE_EXTERNAL_STORAGE allow >/dev/null 2>&1 || true
if "$UI" has "去授权" >/dev/null 2>&1; then
    # 兜底：若弹窗仍出现，点「去授权」后直接回桌面再重启应用
    "$UI" key 4; sleep 1
    "$UI" start >/dev/null; sleep 1
    "$UI" tap_desc "更多" 5 >/dev/null || "$UI" tap 960 1031; sleep 1
    tap_text "下载中心" >/dev/null 2>&1 || true
    sleep 1
fi
# 文件管理是下载中心里的一个 Tab：先确保仍在下载中心，再点 Tab
if ! "$UI" has "下载中" >/dev/null 2>&1; then
    "$UI" start >/dev/null; sleep 1
    "$UI" tap_desc "更多" 5 >/dev/null || "$UI" tap 960 1031; sleep 1
    tap_text "下载中心"
fi
if open_tab "文件管理" "全部文件"; then ok "文件管理分类页"; else bad "文件管理分类页未出现"; fi
C=$( "$UI" find "=下载" )
if [ -n "$C" ]; then
    read -r CX CY <<< "$C"
    "$UI" tap "$CX" "$CY"
    sleep 1.5
    check_has "下载（" "进入下载目录（列表含条目数）"
else
    bad "找不到「下载」目录入口"
fi

echo "[4] 长按文件 → 操作菜单"
# 取列表里第一个真实文件（带大小信息的行）。列表是懒加载的：先看可见区，
# 找不到再逐个扩展名向下滑动查找（只 dump 不滚动会漏掉可见区之外的文件）
FIRST=$("$UI" dump | grep -E "\.(docx|pdf|epub|txt|mp4|zip)" | head -1)
if [ -z "$FIRST" ]; then
    for ext in docx pdf epub txt mp4 zip; do
        if "$UI" scroll_to "\.$ext" 10 >/dev/null 2>&1; then
            FIRST=$("$UI" dump | grep -E "\.$ext" | head -1)
            [ -n "$FIRST" ] && break
        fi
    done
fi
if [ -n "$FIRST" ]; then
    FX=$(echo "$FIRST" | cut -f2); FY=$(echo "$FIRST" | cut -f3)
    FNAME=$(echo "$FIRST" | cut -f1)
    echo "     目标：$FNAME ($FX,$FY)"
    "$UI" long "$FX" "$FY"
    for item in 打开方式 复制 移动 重命名 多选 删除 "压缩为" 属性 分享; do
        check_has "$item" "菜单项「$item」"
    done

    echo "[5] 打开方式子菜单"
    C=$( "$UI" find "=打开方式" ); [ -n "$C" ] && { read -r c1 c2 <<< "$C"; "$UI" tap "$c1" "$c2"; }
    sleep 1
    check_has "打开|阅读器|预览|漫画|播放器|图片查看器|进入文件夹" "打开方式已展开"

    echo "[6] 属性对话框"
    # 子菜单展开后菜单项整体下移；先收起子菜单，再按最新 dump 定位「属性」
    C=$( "$UI" find "=打开方式" ); [ -n "$C" ] && { read -r c1 c2 <<< "$C"; "$UI" tap "$c1" "$c2"; }
    sleep 1
    C=$( "$UI" find "=属性" )
    if [ -z "$C" ]; then
        bad "收起子菜单后找不到「属性」"
    else
        read -r c1 c2 <<< "$C"; "$UI" tap "$c1" "$c2"
        check_wait "名称" 8 "属性对话框打开"
        C=$( "$UI" find "=关闭" ); [ -n "$C" ] && { read -r c1 c2 <<< "$C"; "$UI" tap "$c1" "$c2"; }
        sleep 1
    fi
else
    bad "下载目录里没找到可长按的文件"
fi

echo "[7] docx 用 Office 阅读器打开"
"$UI" key 4; sleep 1                     # 退出文件管理回下载中心
C=$( "$UI" find "=文件管理" ); [ -n "$C" ] && { read -r c1 c2 <<< "$C"; "$UI" tap "$c1" "$c2"; }
sleep 1
COORD=$( "$UI" find "=下载" )
[ -n "$COORD" ] && { read -r c1 c2 <<< "$COORD"; "$UI" tap "$c1" "$c2"; sleep 1.5; }
# 列表懒加载：先在可见区找，找不到再向下滑动找（P3），避免「文件在下面没滑到」误判为不存在
DOC=$("$UI" dump | grep -E "\.docx" | head -1)
if [ -z "$DOC" ] && "$UI" scroll_to "\.docx" 8 >/dev/null 2>&1; then
    DOC=$("$UI" dump | grep -E "\.docx" | head -1)
fi
if [ -n "$DOC" ]; then
    DX=$(echo "$DOC" | cut -f2); DY=$(echo "$DOC" | cut -f3)
    "$UI" tap "$DX" "$DY"
    check_wait "\.docx" 20 "docx 阅读器顶栏显示文件名"
    "$UI" shot "$HERE/last-docx.png" 2>/dev/null && echo "  · 截图：$HERE/last-docx.png"
    # 收尾：退出阅读器与文件管理，下次运行从首页开始（避免残留页面导致定位失败）
    "$UI" key 4; sleep 1
    "$UI" key 4; sleep 1
    "$UI" key 4; sleep 1
else
    bad "下载目录没有 docx 文件"
fi

echo
echo "[崩溃检查]"
if "$CRASH" --check 2>&1 | sed 's/^/  /'; then :; else
    bad "回归期间发生崩溃/ANR（见上方堆栈）"
fi

echo
echo "==== 结果：通过 $PASS / 失败 $FAIL ===="
[ "$FAIL" -eq 0 ] && exit 0 || exit 1

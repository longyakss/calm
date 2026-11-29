#!/usr/bin/env bash
# 本地大模型接入（网络受限时优先用）：把问题发给 Ollama 里的模型
#
# 用法：
#   ./ask-local.sh "解释这段代码在做什么"
#   ./ask-local.sh -f calmsrc.kt "这段代码有什么 bug"     # 附带文件
#   ./ask-local.sh -f a.kt -f b.kt "对比这两个类"          # 多文件
#   cat x.kt | ./ask-local.sh -f - "审查代码"              # 从 stdin
#   ./ask-local.sh -n 4096 -c 500 "简要说明"                # 调 ctx / 输出上限
#   ./ask-local.sh --stats                                  # 看模型驻留状态
#
# 环境变量：LOCAL_MODEL / OLLAMA_URL / MAX_FILE_CHARS
#
# 设计要点（踩过坑）：
# 1) 30B 冷启动慢（~18s），脚本提示首字延迟，避免"以为卡死"
# 2) 长文件撑爆上下文/内存 → 默认截断 MAX_FILE_CHARS（头 70% + 尾 30%）
# 3) 流式输出，随时看到进度
# 4) prompt 走环境变量传给 python，避免命令行长度/转义问题

set -uo pipefail

MODEL="${LOCAL_MODEL:-qwen3-coder:30b}"
URL="${OLLAMA_URL:-http://127.0.0.1:11434}"
MAX_FILE_CHARS="${MAX_FILE_CHARS:-20000}"
NUM_CTX="${NUM_CTX:-8192}"
NUM_PREDICT=""
FILES=()
WORDS=()

usage() { sed -n '2,20p' "$0" | sed 's/^# \{0,1\}//'; exit 0; }

check_server() {
    if ! curl -s --max-time 5 "$URL/api/tags" >/dev/null 2>&1; then
        echo "✗ Ollama 无响应（$URL）" >&2
        echo "  启动：C:\\AI\\zibiancheng\\start-ollama.bat" >&2
        return 1
    fi
}

show_stats() {
    check_server || exit 1
    echo "=== 已安装模型 ==="
    curl -s --max-time 10 "$URL/api/tags" | python -c "
import json,sys
for m in json.load(sys.stdin).get('models',[]):
    print(' ', m['name'], round(m.get('size',0)/1e9,1),'GB', m.get('details',{}).get('quantization_level',''))
"
    echo "=== 驻留状态 ==="
    curl -s --max-time 10 "$URL/api/ps" | python -c "
import json,sys
ms=json.load(sys.stdin).get('models',[])
print('  （无驻留，首次提问会冷启动）' if not ms else '')
for m in ms:
    print(' ', m.get('name'), '内存', round(m.get('size',0)/1e9,1),'GB / 显存', round(m.get('size_vram',0)/1e9,1),'GB')
"
}

while [ $# -gt 0 ]; do
    case "$1" in
        -h|--help) usage ;;
        --stats) show_stats; exit 0 ;;
        -f) shift; FILES+=("${1:-}") ;;
        -c) shift; NUM_PREDICT="${1:-}" ;;
        -n) shift; NUM_CTX="${1:-8192}" ;;
        *) WORDS+=("$1") ;;
    esac
    shift
done
[ ${#WORDS[@]} -eq 0 ] && [ ${#FILES[@]} -eq 0 ] && usage

check_server || exit 1

PROMPT=""
for f in "${FILES[@]:-}"; do
    [ -z "$f" ] && continue
    if [ "$f" = "-" ]; then
        content=$(cat); fname="<stdin>"
    else
        [ -f "$f" ] || { echo "✗ 文件不存在：$f" >&2; exit 1; }
        content=$(cat "$f"); fname="$f"
    fi
    total=${#content}
    if [ "$total" -gt "$MAX_FILE_CHARS" ]; then
        hl=$((MAX_FILE_CHARS * 7 / 10)); tl=$((MAX_FILE_CHARS - hl))
        content="${content:0:$hl}

... (此处省略 $((total - MAX_FILE_CHARS)) 字符) ...

${content: -$tl}"
        echo "⚠ $fname 过长（$total 字符），已截断" >&2
    fi
    PROMPT+="===== 文件：$fname ====="$'\n'"$content"$'\n\n'
done
PROMPT+="${WORDS[*]:-}"

export ASK_PROMPT="$PROMPT" ASK_MODEL="$MODEL" ASK_URL="$URL" \
       ASK_NCTX="$NUM_CTX" ASK_NPREDICT="$NUM_PREDICT"

echo "→ $MODEL (ctx=$NUM_CTX)，等待首字…" >&2
python - <<'PY'
import json, os, sys, time, urllib.request

url = os.environ["ASK_URL"].rstrip("/") + "/api/generate"
opts = {"temperature": 0.2, "num_ctx": int(os.environ["ASK_NCTX"])}
npred = os.environ.get("ASK_NPREDICT", "")
if npred:
    opts["num_predict"] = int(npred)

payload = {
    "model": os.environ["ASK_MODEL"],
    "prompt": os.environ["ASK_PROMPT"],
    "options": opts,
    "stream": True,
}

req = urllib.request.Request(
    url,
    data=json.dumps(payload).encode(),
    headers={"Content-Type": "application/json"},
)
t0 = time.time()
first = None
nchars = 0
try:
    with urllib.request.urlopen(req, timeout=900) as resp:
        for raw in resp:
            if not raw.strip():
                continue
            try:
                obj = json.loads(raw)
            except Exception:
                continue
            piece = obj.get("response") or ""
            if piece:
                if first is None:
                    first = time.time() - t0
                    print(f"⏱ 首字延迟 {first:.1f}s", file=sys.stderr)
                nchars += len(piece)
                print(piece, end="", flush=True)
            if obj.get("done"):
                break
    total = time.time() - t0
    rate = nchars / total if total > 0 else 0
    print(file=sys.stderr)
    print(f"⏱ 输出 {nchars} 字符 / {total:.1f}s（{rate:.1f} 字/秒）", file=sys.stderr)
except Exception as e:
    print(f"\n✗ 请求失败：{e}", file=sys.stderr)
    sys.exit(1)
PY

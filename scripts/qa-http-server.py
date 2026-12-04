"""Calm 下载链路的本地 HTTP 回归服务（不依赖外网）。

用途：MuMu / 真机的下载链路回归。模拟器访问宿主机用 http://10.0.2.2:8712/...

路径：
- GET /sample.mp4      小文件，支持 Range（测断点续传）
- GET /slow.mp4        ~20KB/s 慢速流（测暂停/继续，避免瞬间下完）
- GET /big.bin         40MB（测分段多连接）
- GET /stream.m3u8     单层清单 + /seg0.ts /seg1.ts（测 m3u8 解析与合并）
- GET /sample.metalink 多镜像 metalink（测展开与「N 镜像」展示）
- GET /page.html       返回 HTML（测「链接返回网页」的过期识别）

测试媒体不随仓库提交。首次使用先生成：
    ffmpeg -y -f lavfi -i testsrc=duration=10:size=640x360:rate=25 \\
           -f lavfi -i sine=frequency=440:duration=10 \\
           -c:v libx264 -preset veryfast -c:a aac -shortest sample.mp4
    ffmpeg -y -f lavfi -i testsrc=duration=5:size=640x360:rate=25 \\
           -c:v libx264 -preset veryfast -f mpegts seg0.ts
    ffmpeg -y -f lavfi -i testsrc=duration=5:size=640x360:rate=25 -vf hue=h=90 \\
           -c:v libx264 -preset veryfast -f mpegts seg1.ts
缺失的文件会被跳过（HTTP 404），并在启动日志里列出。

运行：python scripts/qa-http-server.py [port]
"""
import http.server
import os
import re
import socketserver
import sys
import time

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "qa-fixtures")
PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 8712


class Handler(http.server.BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'

    def log_message(self, fmt, *args):
        sys.stderr.write("%s - %s\n" % (self.address_string(), fmt % args))

    def _send_bytes(self, path, content_type, support_range=True, delay_per_chunk=0.0, chunk=64 * 1024):
        if not os.path.exists(path):
            self.send_error(404, "missing test media: %s" % os.path.basename(path))
            return
        size = os.path.getsize(path)
        rng = self.headers.get('Range')
        start, end = 0, size - 1
        if rng and support_range:
            m = re.match(r'bytes=(\d*)-(\d*)', rng)
            if m:
                if m.group(1):
                    start = int(m.group(1))
                if m.group(2):
                    end = min(int(m.group(2)), size - 1)
                self.send_response(206)
                self.send_header('Content-Range', 'bytes %d-%d/%d' % (start, end, size))
            else:
                self.send_response(200)
        else:
            self.send_response(200)
        self.send_header('Content-Type', content_type)
        self.send_header('Content-Length', str(end - start + 1))
        self.send_header('Accept-Ranges', 'bytes' if support_range else 'none')
        self.send_header('Access-Control-Allow-Origin', '*')
        self.end_headers()
        with open(path, 'rb') as f:
            f.seek(start)
            remaining = end - start + 1
            while remaining > 0:
                data = f.read(min(chunk, remaining))
                if not data:
                    break
                try:
                    self.wfile.write(data)
                except (BrokenPipeError, ConnectionResetError):
                    return
                remaining -= len(data)
                if delay_per_chunk:
                    self.wfile.flush()
                    time.sleep(delay_per_chunk)

    def _send_text(self, body_bytes, content_type):
        self.send_response(200)
        self.send_header('Content-Type', content_type)
        self.send_header('Content-Length', str(len(body_bytes)))
        self.send_header('Access-Control-Allow-Origin', '*')
        self.end_headers()
        self.wfile.write(body_bytes)

    def do_HEAD(self):
        """HEAD 只回头部，便于快速探测媒体是否存在（不带大文件传输）"""
        p = self.path.split('?')[0]
        name = p.lstrip('/').split('/')[0]
        if p == '/stream.m3u8' or p == '/page.html' or p == '/sample.metalink':
            self.send_response(200)
            self.send_header('Content-Length', '0')
            self.end_headers()
            return
        path = os.path.join(ROOT, name)
        if p != '/' + name or not os.path.exists(path):
            self.send_error(404)
            return
        self.send_response(200)
        self.send_header('Content-Length', str(os.path.getsize(path)))
        self.send_header('Accept-Ranges', 'bytes')
        self.end_headers()

    def do_GET(self):
        p = self.path.split('?')[0]
        if p == '/sample.mp4':
            self._send_bytes(os.path.join(ROOT, 'sample.mp4'), 'video/mp4')
        elif p == '/video_baseline.mp4':
            # 兼容性最好的测试视频（H.264 Constrained Baseline / yuv420p）。
            # 注意：不要用 ffmpeg 默认参数生成的 mp4 —— 那会是 High 4:4:4 Predictive / yuv444p，
            # 手机硬解基本都不支持，播放器会报 DECODER_INIT_FAILED（2026-12-05 真机实测踩坑）。
            self._send_bytes(os.path.join(ROOT, 'video_baseline.mp4'), 'video/mp4')
        elif p == '/big.bin':
            self._send_bytes(os.path.join(ROOT, 'big.bin'), 'application/octet-stream')
        elif p == '/slow.mp4':
            # 64KB / 0.25s ≈ 256KB/s；大文件下足够长，便于观察暂停
            self._send_bytes(os.path.join(ROOT, 'big.bin'), 'video/mp4', delay_per_chunk=0.25)
        elif p == '/veryslow.mp4':
            # 8KB / 0.15s ≈ 53KB/s：真机下载 40MB 需约 13 分钟，足够手动点暂停
            self._send_bytes(os.path.join(ROOT, 'big.bin'), 'video/mp4', chunk=8 * 1024, delay_per_chunk=0.15)
        elif p == '/stream.m3u8':
            self._send_text((
                "#EXTM3U\n"
                "#EXT-X-VERSION:3\n"
                "#EXT-X-TARGETDURATION:5\n"
                "#EXT-X-MEDIA-SEQUENCE:0\n"
                "#EXTINF:5.0,\nseg0.ts\n"
                "#EXTINF:5.0,\nseg1.ts\n"
                "#EXT-X-ENDLIST\n"
            ).encode(), 'application/vnd.apple.mpegurl')
        elif p.startswith('/seg') and p.endswith('.ts'):
            self._send_bytes(os.path.join(ROOT, p.lstrip('/')), 'video/mp2t')
        elif p == '/sample.metalink':
            sample = os.path.join(ROOT, 'sample.mp4')
            if not os.path.exists(sample):
                self.send_error(404, "missing sample.mp4")
                return
            self._send_text((
                '<?xml version="1.0" encoding="UTF-8"?>\n'
                '<metalink xmlns="urn:ietf:params:xml:ns:metalink">\n'
                '  <file name="metalink-sample.mp4">\n'
                '    <size>%d</size>\n'
                '    <url>http://10.0.2.2:%d/sample.mp4</url>\n'
                '    <url>http://127.0.0.1:%d/sample.mp4</url>\n'
                '  </file>\n'
                '</metalink>\n' % (os.path.getsize(sample), PORT, PORT)
            ).encode(), 'application/metalink4+xml')
        elif p == '/page.html':
            self._send_text(b'<html><body>login required</body></html>', 'text/html; charset=utf-8')
        else:
            self.send_error(404)


class Threading(http.server.ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True


if __name__ == '__main__':
    missing = [n for n in ('sample.mp4', 'seg0.ts', 'seg1.ts', 'big.bin') if not os.path.exists(os.path.join(ROOT, n))]
    sys.stderr.write('serving %s on 0.0.0.0:%d\n' % (ROOT, PORT))
    if missing:
        sys.stderr.write('missing test media (those paths will 404): %s\n' % ', '.join(missing))
    Threading(('0.0.0.0', PORT), Handler).serve_forever()

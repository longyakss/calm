// ==UserScript==
// @name        Calm YouTube Resolver
// @namespace   calm.resolver
// @description 调 innertube VISIONOS 客户端解析 YouTube 视频直链（音视频双流），交给 Calm 原生下载器合并下载
// @match       *://*.youtube.com/*
// @match       *://youtu.be/*
// @match       *://m.youtube.com/*
// @run-at      document-idle
// ==/UserScript==

/**
 * 解析器热更新脚本（定版 #15）。
 *
 * 作用：YouTube 解析逻辑下沉到用户脚本，站点改版只需更新本脚本、无需发版。
 * app 侧保留 Kotlin YouTubeResolver 作为「脚本未安装/失败」时的回退路径。
 *
 * 依赖桥接：
 *   CalmBridge.fetchJsonAsync(cbId, url, jsonBody, referer, userAgent) —— POST innertube（带 UA 绕过 CORS）
 *   CalmBridge.enqueueDownloadAsync(cbId, videoUrl, fileName, referer) —— 视频流直链入队（不经 base64）
 * 说明：视频/音频是两条直链，合并字幕逻辑在 App 侧（与内置 YouTubeResolver 的 isYtMerge 一致）；
 *       脚本只负责把「视频流」入队，音频流作为第二条任务入队，App 侧 Worker 做合并。
 */
(function () {
  if (window.__calmYtResolver) return;
  window.__calmYtResolver = true;

  function videoIdFrom(url) {
    var m = url.match(/[?&]v=([A-Za-z0-9_-]{11})/);
    if (m) return m[1];
    m = url.match(/\/(shorts|live)\/([A-Za-z0-9_-]{11})/);
    if (m) return m[2];
    m = url.match(/youtu\.be\/([A-Za-z0-9_-]{11})/);
    return m ? m[1] : null;
  }

  var VISIONOS_UA =
    'Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15';

  /** 供 App/页面调用：解析当前页面，拿到结果后回调 cb(result, err) */
  window.__calmResolveYouTube = function (cb) {
    var vid = videoIdFrom(location.href);
    if (!vid) { cb && cb(null, '未识别 YouTube 视频 ID'); return; }

    var endpoint = 'https://www.youtube.com/youtubei/v1/player?prettyPrint=false';
    var body = JSON.stringify({
      videoId: vid,
      contentCheckOk: true,
      racyCheckOk: true,
      context: {
        client: {
          clientName: 'VISIONOS',
          clientVersion: '1.02',
          deviceMake: 'Apple',
          deviceModel: 'RealityDevice17,1',
          osName: 'visionOS',
          osVersion: '26.5.23O471',
          hl: 'en',
          gl: 'US'
        }
      }
    });

    var cbId = 'yt' + Date.now();
    window.__calmYtCb = window.__calmYtCb || {};
    window.__calmYtCb[cbId] = function (payload) {
      try {
        if (typeof payload !== 'string' || payload.indexOf('ERR:') === 0) {
          cb && cb(null, (payload || '').replace('ERR:', '') || '抓取失败');
          return;
        }
        var d = JSON.parse(payload);
        var status = d.playabilityStatus && d.playabilityStatus.status;
        if (status !== 'OK') {
          var reason = d.playabilityStatus && d.playabilityStatus.reason;
          cb && cb(null, reason || ('不可解析 status=' + status));
          return;
        }
        var title = (d.videoDetails && d.videoDetails.title) || vid;
        var fmts = d.streamingData && d.streamingData.adaptiveFormats || [];
        var bestVideo = null, bestAudio = null, bestVideoScore = -1, bestAudioScore = -1;
        for (var i = 0; i < fmts.length; i++) {
          var f = fmts[i];
          if (f.signatureCipher) continue;
          var u = f.url;
          if (!u) continue;
          var mime = (f.mimeType || '').toLowerCase();
          var size = f.contentLength || 0;
          if (mime.indexOf('video/mp4') === 0) {
            var h = f.height || 0;
            var prefer = mime.indexOf('avc1') >= 0 ? 5000 : 0;
            var score = h * 10 + (f.itag || 0) + prefer;
            if (score > bestVideoScore && h >= 240 && h <= 2160) { bestVideoScore = score; bestVideo = f; }
          } else if (mime.indexOf('audio/') === 0 && mime.indexOf('mp4a') >= 0) {
            if (size > bestAudioScore) { bestAudioScore = size; bestAudio = f; }
          }
        }
        cb && cb({
          videoId: vid,
          title: title,
          videoUrl: (bestVideo && bestVideo.url) || '',
          audioUrl: (bestAudio && bestAudio.url) || ''
        }, null);
      } catch (e) {
        cb && cb(null, '解析异常：' + (e.message || e));
      }
    };

    if (window.CalmBridge && window.CalmBridge.fetchJsonAsync) {
      window.CalmBridge.fetchJsonAsync(cbId, endpoint, body, 'https://www.youtube.com/', VISIONOS_UA);
    } else {
      cb && cb(null, 'CalmBridge.fetchJsonAsync 不可用（需较新版本 App），请用内置解析器');
    }
  };

  /** 便捷：解析并把视频流入队（供 App 嗅探面板调用时直接下载）。返回 {ok, reason} via cb */
  window.__calmResolveAndEnqueueYouTube = function (cb) {
    window.__calmResolveYouTube(function (r, err) {
      if (err) { cb && cb({ ok: false, reason: err }); return; }
      if (!r.videoUrl) { cb && cb({ ok: false, reason: '未找到视频流' }); return; }
      var cbId = 'dl' + Date.now();
      window.__calmDlCb = window.__calmDlCb || {};
      window.__calmDlCb[cbId] = function (payload) {
        cb && cb(payload === 'ok' ? { ok: true } : { ok: false, reason: (payload || '').replace('ERR:', '') });
      };
      window.CalmBridge.enqueueDownloadAsync(cbId, r.videoUrl, (r.title || 'youtube') + '.mp4', 'https://www.youtube.com/');
    });
  };
})();

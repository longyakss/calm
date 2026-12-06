// ==UserScript==
// @name        Calm Bilibili Resolver
// @namespace   calm.resolver
// @description 调 B 站 view + playurl 接口解析视频直链（单文件 mp4），交给 Calm 原生下载器下载
// @match       *://*.bilibili.com/video/*
// @match       *://b23.tv/*
// @run-at      document-idle
// ==/UserScript==

/**
 * 解析器热更新脚本（定版 #15）。
 *
 * B 站解析逻辑下沉到用户脚本，站点改版只需更新本脚本。app 侧保留 Kotlin BilibiliResolver 作回退。
 *
 * 依赖桥接：
 *   CalmBridge.fetchHtmlAsync(cbId, url, referer) —— GET playurl（B 站接口是 GET + Referer 校验）
 *   CalmBridge.enqueueDownloadAsync(cbId, url, fileName, referer) —— 直链入队（CDN 要求 Referer=bilibili）
 */
(function () {
  if (window.__calmBiliResolver) return;
  window.__calmBiliResolver = true;

  var UA =
    'Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36';

  function bvidFrom(url) {
    var m = url.match(/(BV[A-Za-z0-9]{10})/);
    return m ? m[1] : null;
  }

  /** 供 App/页面调用：解析当前页面，回调 cb(result, err) */
  window.__calmResolveBilibili = function (cb) {
    var bvid = bvidFrom(location.href);
    if (!bvid) { cb && cb(null, '未识别 B 站 BV 号'); return; }

    var cbId = 'b' + Date.now();
    window.__calmBiliCb = window.__calmBiliCb || {};

    // 第一步：view 接口拿 cid + title
    window.__calmBiliCb[cbId + '_v'] = function (payload) {
      if (typeof payload !== 'string' || payload.indexOf('ERR:') === 0) {
        cb && cb(null, 'view 接口失败：' + (payload || '').replace('ERR:', ''));
        return;
      }
      try {
        var view = JSON.parse(payload);
        var data = view.data;
        if (!data) { cb && cb(null, '视频信息缺失'); return; }
        var title = data.title || bvid;
        var cid = data.cid;
        if (!cid) { cb && cb(null, '未找到分 P 信息'); return; }

        // 第二步：playurl 接口拿 durl 直链
        var playId = cbId + '_p';
        var playUrl = 'https://api.bilibili.com/x/player/playurl?bvid=' + bvid + '&cid=' + cid +
          '&qn=64&platform=html5&high_quality=1';
        window.__calmBiliCb[playId] = function (p2) {
          if (typeof p2 !== 'string' || p2.indexOf('ERR:') === 0) {
            cb && cb(null, 'playurl 接口失败：' + (p2 || '').replace('ERR:', ''));
            return;
          }
          try {
            var play = JSON.parse(p2);
            var durls = play.data && play.data.durl;
            var d0 = durls && durls[0];
            if (!d0 || !d0.url) { cb && cb(null, '无可用直链（需登录或仅 DASH）'); return; }
            cb && cb({ bvid: bvid, title: title, url: d0.url, size: d0.size || 0 }, null);
          } catch (e) { cb && cb(null, '解析异常：' + (e.message || e)); }
        };
        window.CalmBridge.fetchHtmlAsync(playId, playUrl, 'https://m.bilibili.com/');
      } catch (e) { cb && cb(null, '解析异常：' + (e.message || e)); }
    };

    var viewUrl = 'https://api.bilibili.com/x/web-interface/view?bvid=' + bvid;
    window.CalmBridge.fetchHtmlAsync(cbId + '_v', viewUrl, 'https://m.bilibili.com/');
  };

  /** 解析并直接入队下载 */
  window.__calmResolveAndEnqueueBilibili = function (cb) {
    window.__calmResolveBilibili(function (r, err) {
      if (err) { cb && cb({ ok: false, reason: err }); return; }
      var cbId = 'bdl' + Date.now();
      window.__calmDlCb = window.__calmDlCb || {};
      window.__calmDlCb[cbId] = function (payload) {
        cb && cb(payload === 'ok' ? { ok: true } : { ok: false, reason: (payload || '').replace('ERR:', '') });
      };
      window.CalmBridge.enqueueDownloadAsync(cbId, r.url, (r.title || 'bilibili') + '.mp4', 'https://m.bilibili.com/');
    });
  };
})();

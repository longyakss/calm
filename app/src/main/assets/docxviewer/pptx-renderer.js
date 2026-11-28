/*
 * Calm PPTX 渲染器（离线，依赖 JSZip）
 * 思路：直接解析 OOXML —— 读取 ppt/presentation.xml 得到页面尺寸与页序，
 * 逐页读取 slideN.xml，还原形状位置/尺寸、文本框（含项目符号、加粗、对齐、字号）、
 * 表格、图片（从 ppt/media 取 data），用绝对定位画在固定比例的页面容器里。
 */
(function () {
  var NS_A = 'http://schemas.openxmlformats.org/drawingml/2006/main';
  var NS_P = 'http://schemas.openxmlformats.org/presentationml/2006/main';
  var NS_R = 'http://schemas.openxmlformats.org/officeDocument/2006/relationships';
  var EMU_PER_PT = 12700;

  // 名称比较用 localName，避免命名空间前缀差异
  function tags(root, name) {
    return Array.prototype.slice.call(root.getElementsByTagNameNS('*', name));
  }
  function first(root, name) {
    var t = tags(root, name);
    return t.length ? t[0] : null;
  }
  function attr(el, name) {
    return el ? el.getAttribute(name) : null;
  }
  /** 取 a:rPr / a:defRPr / a:pPr 上的属性（允许带或不带命名空间前缀） */
  function rattr(el, name) {
    if (!el) return null;
    return el.getAttribute('a:' + name) || el.getAttribute(name);
  }

  function parseXml(text) {
    return new DOMParser().parseFromString(text, 'application/xml');
  }

  /** 解析颜色：srgbClr / schemeClr（简化给出常用主题色）/ 无则 null */
  function colorOf(container, tag) {
    if (!container) return null;
    var el = container.getElementsByTagNameNS('*', tag)[0];
    if (!el) return null;
    var srgb = attr(el, 'val');
    // schemeClr 走简化主题映射（默认 Office 主题）
    var scheme = {
      tx1: '#000000', tx2: '#44546a', bg1: '#ffffff', bg2: '#e7e6e6',
      accent1: '#4472c4', accent2: '#ed7d31', accent3: '#a5a5a5',
      accent4: '#ffc000', accent5: '#5b9bd5', accent6: '#70ad47',
      dk1: '#000000', lt1: '#ffffff', dk2: '#44546a', lt2: '#e7e6e6', hlink: '#0563c1'
    };
    if (srgb && scheme[srgb]) return scheme[srgb];
    if (srgb && /^[0-9a-fA-F]{6}$/.test(srgb)) return '#' + srgb;
    return null;
  }

  /** EMU → px（按 96dpi：1pt = 12700EMU，1pt = 4/3 px） */
  function emuToPx(emu, scale) {
    return (parseInt(emu, 10) || 0) / EMU_PER_PT * (4 / 3) * scale;
  }

  /** 解析一个 a:p 段落 → {html, level, align, bullet} */
  function parseParagraph(p) {
    var pPr = p.getElementsByTagNameNS('*', 'pPr')[0];
    var level = parseInt(rattr(pPr, 'lvl') || '0', 10);
    var align = rattr(pPr, 'algn') || '';
    var hasBullet = false, bulletChar = '•';
    if (pPr) {
      var buNone = pPr.getElementsByTagNameNS('*', 'buNone')[0];
      var buChar = pPr.getElementsByTagNameNS('*', 'buChar')[0];
      var buAuto = pPr.getElementsByTagNameNS('*', 'buAutoNum')[0];
      if (buChar) { hasBullet = true; bulletChar = attr(buChar, 'char') || '•'; }
      else if (buAuto) { hasBullet = true; }
      else if (!buNone) {
        // 占位符语义：正文级别通常自带项目符号
        hasBullet = true;
      }
    }
    var parts = [];
    var runs = p.getElementsByTagNameNS('*', 'r');
    for (var i = 0; i < runs.length; i++) {
      var r = runs[i];
      var t = r.getElementsByTagNameNS('*', 't')[0];
      if (!t) continue;
      var rPr = r.getElementsByTagNameNS('*', 'rPr')[0];
      var txt = escapeHtml(t.textContent || '');
      if (!txt) continue;
      var style = [];
      var b = rattr(rPr, 'b');
      if (b === '1' || b === 'true') style.push('font-weight:700');
      var it = rattr(rPr, 'i');
      if (it === '1' || it === 'true') style.push('font-style:italic');
      var u = rattr(rPr, 'u');
      if (u && u !== 'none') style.push('text-decoration:underline');
      var sz = rattr(rPr, 'sz');
      if (sz) style.push('font-size:' + (parseInt(sz, 10) / 100).toFixed(1) + 'pt');
      var fill = r.getElementsByTagNameNS('*', 'solidFill')[0];
      var c = colorOf(fill, 'srgbClr') || colorOf(fill, 'schemeClr');
      if (c) style.push('color:' + c);
      parts.push(style.length ? '<span style="' + style.join(';') + '">' + txt + '</span>' : txt);
    }
    // 段内换行 a:br
    return { html: parts.join(''), level: level, align: align, bullet: hasBullet, bulletChar: bulletChar };
  }

  function escapeHtml(s) {
    return String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
  }

  /** 文本框 → HTML */
  function renderTextBox(sp, scale) {
    var body = sp.getElementsByTagNameNS('*', 'txBody')[0];
    if (!body) return '';
    var paras = body.getElementsByTagNameNS('*', 'p');
    var html = '';
    var alignMap = { ctr: 'center', r: 'right', just: 'justify' };
    for (var i = 0; i < paras.length; i++) {
      var info = parseParagraph(paras[i]);
      if (!info.html) { html += '<p style="margin:0 0 .2em 0">&nbsp;</p>'; continue; }
      var indent = info.level * 1.4;
      var prefix = info.bullet ? '<span class="bullet">' + info.bulletChar + '</span>' : '';
      html += '<p style="margin:0 0 .25em 0;padding-left:' + indent + 'em;' +
        (info.align ? 'text-align:' + (alignMap[info.align] || info.align) + ';' : '') + '">' +
        prefix + info.html + '</p>';
    }
    return html;
  }

  /** 表格 → HTML */
  function renderTable(tbl, scale) {
    var rows = tbl.getElementsByTagNameNS('*', 'tr');
    var html = '<table class="ppt-table">';
    for (var r = 0; r < rows.length; r++) {
      var cells = rows[r].getElementsByTagNameNS('*', 'tc');
      html += '<tr>';
      for (var c = 0; c < cells.length; c++) {
        var cell = cells[c];
        var body = cell.getElementsByTagNameNS('*', 'txBody')[0];
        var txt = '';
        if (body) {
          var ps = body.getElementsByTagNameNS('*', 'p');
          for (var k = 0; k < ps.length; k++) txt += parseParagraph(ps[k]).html + '<br>';
        }
        // 单元格底色（tcPr > solidFill），否则白字遇白底看不见
        var tcPr = cell.getElementsByTagNameNS('*', 'tcPr')[0];
        var bgStyle = '';
        if (tcPr) {
          var fill = tcPr.getElementsByTagNameNS('*', 'solidFill')[0];
          var bg = fill ? (colorOf(fill, 'srgbClr') || colorOf(fill, 'schemeClr')) : null;
          if (bg) bgStyle = ' style="background:' + bg + '"';
        }
        html += '<td' + bgStyle + '>' + txt.replace(/<br>$/, '') + '</td>';
      }
      html += '</tr>';
    }
    return html + '</table>';
  }

  /** 从 slide rels 找图片对应的 media 路径 */
  function mediaPathFromRels(relsXml, rId) {
    if (!relsXml) return null;
    var doc = parseXml(relsXml);
    var rels = doc.getElementsByTagNameNS('*', 'Relationship');
    for (var i = 0; i < rels.length; i++) {
      if (attr(rels[i], 'Id') === rId) {
        var target = attr(rels[i], 'Target') || '';
        // Target 形如 ../media/image1.png
        return 'ppt/' + target.replace(/^\.\.\//, '');
      }
    }
    return null;
  }

  /** 主入口 */
  window.calmRenderPptx = function (b64, opts) {
    opts = opts || {};
    var statusEl = document.getElementById('status');
    var container = document.getElementById('container');
    var TRACE = function (s) { statusEl.classList.remove('hide'); statusEl.textContent = '[trace] ' + s; };
    TRACE('entered, b64len=' + (b64 ? b64.length : 'null'));
    function fail(msg) {
      clearTimeout(guard);
      statusEl.classList.remove('hide');
      statusEl.textContent = '无法打开 PPTX：' + msg;
    }
    function done() {
      clearTimeout(guard);
      statusEl.classList.add('hide');
      if (window.CalmBridge && window.CalmBridge.docxReady) {
        window.CalmBridge.docxReady(container.scrollHeight);
      }
      document.title = 'CALM_DOCX_READY';
    }

    // 兜底超时：任何一步卡住都给出可读错误，而不是永远停在"正在渲染"
    var guard = setTimeout(function () {
      if (!container.querySelector('.ppt-slide')) fail('渲染超时（10 秒）');
    }, 10000);

    try {
      var bin = atob(b64);
      var bytes = new Uint8Array(bin.length);
      for (var i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);

      // JSZip 3.x 在浏览器下挂到 window.JSZip（旧版才是 window.zip）
      var Zip = window.JSZip || window.zip;
      if (!Zip) { fail('缺少 JSZip 依赖'); return; }

      var zipRef = null;
      Zip.loadAsync(bytes).then(function (zip) {
        zipRef = zip;
        // 1. 页面尺寸
        var presEntry = zip.file('ppt/presentation.xml');
        if (!presEntry) throw new Error('不是有效的 PPTX（缺少 ppt/presentation.xml）');
        return presEntry.async('string').then(function (presXml) {
          var pres = parseXml(presXml);
          var sldSz = first(pres, 'sldSz');
          var pageW = emuToPx(attr(sldSz, 'cx') || 9144000, 1);
          var pageH = emuToPx(attr(sldSz, 'cy') || 6858000, 1);

          // 2. 页序：优先 rels 中 slide 类型顺序（XML DOM 下 getAttribute('r:id') 返回 null，
          //    必须用 getAttributeNS 才能取到带前缀的 r:id）
          var relsXml = null;
          var relsEntry = zip.file('ppt/_rels/presentation.xml.rels');
          var relsP = relsEntry ? relsEntry.async('string') : Promise.resolve('');
          return relsP.then(function (rx) {
            relsXml = rx;
            var relMap = {};      // rId → ppt/slides/slideN.xml
            var slideOrder = [];  // rels 中出现 slide 类型的顺序
            try {
              var rd = parseXml(rx);
              var rels = rd.getElementsByTagNameNS('*', 'Relationship');
              for (var k = 0; k < rels.length; k++) {
                var type = attr(rels[k], 'Type') || '';
                if (!/\/slide$/.test(type)) continue;
                var target = attr(rels[k], 'Target') || '';
                var path = 'ppt/' + target.replace(/^\.\.\//, '');
                relMap[attr(rels[k], 'Id')] = path;
                slideOrder.push(path);
              }
            } catch (e) { /* rels 解析失败 → 走兜底 */ }

            var files = [];
            var sldIds = tags(pres, 'sldId');
            for (var s = 0; s < sldIds.length; s++) {
              var rid = sldIds[s].getAttributeNS(NS_R, 'id') ||
                        sldIds[s].getAttribute('r:id');
              var p0 = rid ? relMap[rid] : null;
              if (p0 && files.indexOf(p0) < 0) files.push(p0);
            }
            if (!files.length && slideOrder.length) {
              files = slideOrder.filter(function (p, i, a) { return a.indexOf(p) === i; });
            }
            if (!files.length) {
              files = Object.keys(zip.files)
                .filter(function (n) { return /^ppt\/slides\/slide\d+\.xml$/.test(n); })
                .sort(function (a, b) {
                  return parseInt(a.match(/(\d+)/)[1], 10) - parseInt(b.match(/(\d+)/)[1], 10);
                });
            }
            return { files: files, pageW: pageW, pageH: pageH };
          });
        });
      }).then(function (ctx) {
        TRACE('ctx ready, files=' + (ctx && ctx.files ? ctx.files.length : 'null'));
        // 视口宽度决定整体缩放
        var vw = Math.max(320, window.innerWidth - 12);
        var scale = vw / ctx.pageW;
        var out = '';
        var tasks = [];

        ctx.files.forEach(function (path, index) {
          var relPath = path.replace('ppt/slides/', 'ppt/slides/_rels/') + '.rels';
          var p = zipRef.file(path).async('string').then(function (xml) {
            var relsP = zipRef.file(relPath) ? zipRef.file(relPath).async('string') : Promise.resolve(null);
            return relsP.then(function (relsXml) {
              var doc = parseXml(xml);

              // 背景色
              var bgFill = doc.getElementsByTagNameNS('*', 'bg')[0];
              var bg = null;
              if (bgFill) {
                bg = colorOf(bgFill.getElementsByTagNameNS('*', 'solidFill')[0].parentNode, 'srgbClr') ||
                  colorOf(bgFill, 'schemeClr');
              }

              var slideHtml = '<section class="ppt-slide" data-index="' + index + '" style="width:' +
                ctx.pageW + 'px;height:' + ctx.pageH + 'px;transform:scale(' + scale + ');' +
                (bg ? 'background:' + bg + ';' : '') + '">';

              // 形状（sp）/ 图片（pic）/ 表格（graphicFrame）/ 组合（grpSp）
              var shapes = tags(doc, 'sp');
              var pics = tags(doc, 'pic');
              var frames = tags(doc, 'graphicFrame');

              function boxOf(el) {
                var off = first(el, 'off');
                var ext = first(el, 'ext');
                return {
                  left: emuToPx(attr(off, 'x'), 1),
                  top: emuToPx(attr(off, 'y'), 1),
                  w: emuToPx(attr(ext, 'cx'), 1),
                  h: emuToPx(attr(ext, 'cy'), 1)
                };
              }

              function place(el) {
                var ph = el.getElementsByTagNameNS('*', 'ph')[0];
                // 占位符没有 xfrm 时给出常见布局位置（标题/正文）
                if (!first(el, 'off')) {
                  var type = ph ? (attr(ph, 'type') || 'body') : null;
                  if (type === 'title' || type === 'ctrTitle') {
                    return { left: ctx.pageW * 0.07, top: ctx.pageH * 0.08, w: ctx.pageW * 0.86, h: ctx.pageH * 0.2 };
                  }
                  if (type === 'subTitle') {
                    return { left: ctx.pageW * 0.15, top: ctx.pageH * 0.45, w: ctx.pageW * 0.7, h: ctx.pageH * 0.2 };
                  }
                  if (type === 'body' || type === 'obj') {
                    return { left: ctx.pageW * 0.07, top: ctx.pageH * 0.3, w: ctx.pageW * 0.86, h: ctx.pageH * 0.55 };
                  }
                  return null;
                }
                return boxOf(el);
              }

              shapes.forEach(function (sp) {
                var b = place(sp);
                if (!b) return;
                var isTitle = false;
                var ph = sp.getElementsByTagNameNS('*', 'ph')[0];
                if (ph) {
                  var t = attr(ph, 'type');
                  isTitle = (t === 'title' || t === 'ctrTitle');
                }
                var inner = renderTextBox(sp, scale);
                if (!inner.trim()) return;
                slideHtml += '<div class="ppt-shape' + (isTitle ? ' ppt-title' : '') + '" style="left:' + b.left +
                  'px;top:' + b.top + 'px;width:' + b.w + 'px;height:' + b.h + 'px;">' + inner + '</div>';
              });

              frames.forEach(function (fr) {
                var tbl = fr.getElementsByTagNameNS('*', 'tbl')[0];
                if (!tbl) return;
                var b = boxOf(fr);
                slideHtml += '<div class="ppt-shape ppt-frame" style="left:' + b.left + 'px;top:' + b.top +
                  'px;width:' + b.w + 'px;height:' + b.h + 'px;">' + renderTable(tbl, scale) + '</div>';
              });

              var imgTasks = pics.map(function (pic) {
                var b = boxOf(pic);
                var blip = pic.getElementsByTagNameNS('*', 'blip')[0];
                var embed = blip ? (blip.getAttribute('r:embed') || blip.getAttribute('embed')) : null;
                var media = mediaPathFromRels(relsXml, embed);
                if (!media) return Promise.resolve('');
                var f = zipRef.file(media);
                if (!f) return Promise.resolve('');
                return f.async('base64').then(function (data) {
                  var ext = (media.split('.').pop() || 'png').toLowerCase();
                  var mime = ext === 'emf' || ext === 'wmf' ? 'image/png' : 'image/' + (ext === 'jpg' ? 'jpeg' : ext);
                  return '<div class="ppt-shape" style="left:' + b.left + 'px;top:' + b.top + 'px;width:' + b.w +
                    'px;height:' + b.h + 'px;"><img style="width:100%;height:100%;object-fit:contain" src="data:' +
                    mime + ';base64,' + data + '"></div>';
                });
              });

              return Promise.all(imgTasks).then(function (imgs) {
                slideHtml += imgs.join('');
                slideHtml += '<div class="ppt-no">' + (index + 1) + ' / ' + ctx.files.length + '</div>';
                return slideHtml + '</section>';
              });
            });
          });
          tasks.push(p);
        });

        TRACE('slides built=' + tasks.length);
        return Promise.all(tasks).then(function (slides) {
          container.innerHTML = '<div class="ppt-deck" style="width:' + ctx.pageW * scale + 'px">' +
            slides.join('') + '</div>';
          // 缩放后需要撑出真实高度（transform 不影响布局）
          var secs = container.querySelectorAll('.ppt-slide');
          for (var i = 0; i < secs.length; i++) {
            var h = (secs[i].getAttribute('data-index') !== null)
              ? ctx.pageH * scale + 10 : 0;
            secs[i].style.marginBottom = '10px';
            secs[i].parentNode.style.setProperty('--unused', '0');
          }
          // 用固定高度的占位撑开父容器
          var deck = container.querySelector('.ppt-deck');
          deck.style.height = (ctx.pageH * scale + 10) * secs.length + 'px';
          deck.style.position = 'relative';
          for (var j = 0; j < secs.length; j++) {
            secs[j].style.position = 'absolute';
            secs[j].style.top = (j * (ctx.pageH * scale + 10)) + 'px';
            secs[j].style.transformOrigin = '0 0';
          }
          done();
        });
      }).catch(function (e) {
        fail(String((e && e.stack) ? e.stack : e).slice(0, 300));
      });
    } catch (e) {
      fail('sync: ' + String((e && e.stack) ? e.stack : e).slice(0, 300));
    }
  };
})();

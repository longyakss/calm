javascript:(function(){
  if (window.__calmImgFallback) return;
  window.__calmImgFallback = true;
  window.showImgError = function(im) {
    try {
      if (im.dataset.calmErr) return;
      im.dataset.calmErr = '1';
      var span = document.createElement('span');
      span.style.cssText = 'display:inline-block;padding:8px 12px;border:1px dashed #c66;color:#c66;font-size:13px;border-radius:4px;margin:6px 0;';
      var src = im.getAttribute('src') || '';
      var name = src.split('/').pop();
      try { name = decodeURIComponent(name); } catch (e2) {}
      span.textContent = '[插图加载失败]' + (name ? ': ' + name : '');
      if (im.parentNode) { im.parentNode.replaceChild(span, im); }
    } catch (e) {}
  };
  document.querySelectorAll('img').forEach(function(im) {
    if (im.complete && im.naturalWidth === 0) showImgError(im);
    else im.addEventListener('error', function() { showImgError(im); });
  });
})();

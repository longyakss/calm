(function(){
  // 恢复原文：移除所有译文块，并清掉采集时打的段落标记
  document.querySelectorAll('.calm-trans').forEach(function(d){d.remove();});
  document.querySelectorAll('[data-calm-tid]').forEach(function(el){el.removeAttribute('data-calm-tid');});
})();

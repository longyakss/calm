(function(){
  // 网页文本收集（定版 #11 · 第一档）：
  // - 按「逻辑段落」收集块级元素（p/h1-h6/li/blockquote/td/th），不再把 span 切碎
  // - 用 innerText 而非 childElementCount===0 判断，含 <a>/<b> 等 inline 元素的段落不再被整段跳过
  // - 排除正文区外噪音：导航/页眉/页脚/侧栏/脚本/样式/代码/表单/按钮
  // - 去 150 段硬上限，改 2000 段（几乎覆盖普通文章全文）
  var BLOCK='p,h1,h2,h3,h4,h5,h6,li,blockquote,td,th,figcaption,dd,dt';
  var EXCLUDE='script,style,noscript,code,pre,nav,header,footer,aside,form,button,input,select,textarea,svg,canvas,iframe,.calm-trans';
  function inExcluded(el){
    // 自身或祖先命中排除选择器即跳过
    var n=el;
    while(n&&n!==document.body){
      if(n.matches && n.matches(EXCLUDE)) return true;
      n=n.parentElement;
    }
    return false;
  }
  function visible(el){
    if(!el.offsetParent && getComputedStyle(el).position!=='fixed') return false;
    var cs=getComputedStyle(el);
    return cs.display!=='none' && cs.visibility!=='hidden' && parseFloat(cs.opacity||'1')>0.05;
  }
  var seen=new Set();
  var nodes=[];
  var els=document.querySelectorAll(BLOCK);
  for(var i=0;i<els.length;i++){
    var el=els[i];
    if(nodes.length>=2000) break;
    if(!visible(el)||inExcluded(el)) continue;
    // innerText 取段落完整文本（含 inline 元素的文字），换行压成空格
    var t=(el.innerText||el.textContent||'').replace(/\s+/g,' ').trim();
    if(!t) continue;
    if(t.length<2||t.length>2000) continue;   // 过短(符号)或过长(整块表格)弃掉
    // 去重：同一文本只留一次（页头/页脚常重复）
    if(seen.has(t)) continue;
    seen.add(t);
    nodes.push(t);
  }
  return JSON.stringify(nodes);
})();

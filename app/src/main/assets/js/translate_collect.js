(function(){
  // 网页文本收集（定版 #11 · 第一档）：
  // - 按「逻辑段落」收集块级元素（p/h1-h6/li/blockquote/td/th），不再把 span 切碎
  // - 用 innerText 而非 childElementCount===0 判断，含 <a>/<b> 等 inline 元素的段落不再被整段跳过
  // - 排除正文区外噪音：导航/页眉/页脚/侧栏/脚本/样式/代码/表单/按钮
  // - 去 150 段硬上限，改 2000 段（几乎覆盖普通文章全文）
  // - 每个入选段落打上序号 data-calm-tid，注入端按标记找节点（必须与注入端用同一批节点，
  //   2026-12-08 回归：原先注入端按另一套选择器数下标，译文整体错位到页面工具栏上）
  var BLOCK='p,h1,h2,h3,h4,h5,h6,li,blockquote,td,th,figcaption,dd,dt';
  var EXCLUDE='script,style,noscript,code,pre,nav,header,footer,aside,form,button,input,select,textarea,svg,canvas,iframe,.calm-trans';
  var TID='data-calm-tid';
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
    // 上一轮留下的标记先清掉，序号以本次为准
    el.removeAttribute(TID);
  }
  for(var i=0;i<els.length;i++){
    var el=els[i];
    if(nodes.length>=2000) break;
    if(!visible(el)||inExcluded(el)) continue;
    // 嵌套块（li 里套 p 等）只取最里层，外层的 innerText 与内层重复
    if(el.querySelector(BLOCK)) continue;
    // innerText 取段落完整文本（含 inline 元素的文字），换行压成空格
    var t=(el.innerText||el.textContent||'').replace(/\s+/g,' ').trim();
    if(!t) continue;
    if(t.length<2||t.length>2000) continue;   // 过短(符号)或过长(整块表格)弃掉
    // 去重：同一文本只留一次（页头/页脚常重复）
    if(seen.has(t)) continue;
    seen.add(t);
    el.setAttribute(TID,String(nodes.length));
    nodes.push(t);
  }
  return JSON.stringify(nodes);
})();

// Мост между сайтом учебника и пультом Deixis (вставляется в страницу после загрузки). Сайт не меняется:
// нажатие на абзац, список или врезку выделяет его и показывает кнопку «На экран»; у блока «Практика по уроку» — «Тест в зал».
(function () {
  if (window.__dxBridge) return;
  window.__dxBridge = true;
  var B = window.DeixisBridge;
  if (!B) return;
  var st = document.createElement('style');
  st.textContent =
    '.dx-sel{outline:2px solid #a8733f;outline-offset:3px;border-radius:8px;background:rgba(168,115,63,.09)}' +
    '#dx-go,.dx-test{background:#a8733f;color:#fff;border:0;border-radius:20px;font:700 14px/1 system-ui,sans-serif;padding:11px 16px;box-shadow:0 3px 10px rgba(0,0,0,.3)}' +
    '#dx-go{position:fixed;left:50%;transform:translateX(-50%);bottom:84px;z-index:99999;display:none}' +
    '.dx-test{display:inline-block;margin:8px 0;box-shadow:none}';
  document.head.appendChild(st);
  var go = document.createElement('button');
  go.id = 'dx-go';
  go.textContent = '▶ На экран';
  document.body.appendChild(go);
  var sel = null;
  function route() { return location.hash.replace(/^#/, ''); }
  function clear() { if (sel) sel.classList.remove('dx-sel'); sel = null; go.style.display = 'none'; }
  function text(e) { return (e.textContent || '').replace(/\s+/g, ' ').trim(); }
  function lines(b) {
    var out = [];
    var h = b.previousElementSibling;
    if (h && h.tagName === 'H4') out.push('h|' + text(h));
    if (b.tagName === 'UL' || b.tagName === 'OL') {
      Array.prototype.forEach.call(b.children, function (li) { out.push('li|' + text(li)); });
    } else out.push('p|' + text(b));
    return out;
  }
  document.addEventListener('click', function (e) {
    if (e.target.closest('#dx-go,.dx-test,a,button,input,select,textarea,.labslot,.tblw')) return;
    var b = e.target.closest('.bkles.on > p, .bkles.on > ul, .bkles.on > ol, .bkles.on > .bins');
    if (!b) { clear(); return; }
    if (b === sel) { clear(); return; }
    clear();
    sel = b;
    b.classList.add('dx-sel');
    go.style.display = 'block';
  }, true);
  go.addEventListener('click', function () {
    if (!sel) return;
    B.show(route(), JSON.stringify(lines(sel)));
  });
  window.addEventListener('hashchange', clear);
  function tests() {
    var x = document.querySelector('.bkles.on .bklex');
    if (!x || x.querySelector('.dx-test')) return;
    var t = document.createElement('button');
    t.className = 'dx-test';
    t.textContent = '▶ Тест в зал';
    t.addEventListener('click', function (ev) { ev.stopPropagation(); B.test(route()); });
    x.appendChild(t);
  }
  setInterval(tests, 700);
})();

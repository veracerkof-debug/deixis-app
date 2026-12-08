// Мост между сайтом учебника и пультом Deixis (вставляется в страницу после загрузки). Сайт не меняется:
// нажатие на абзац, список или врезку выделяет его и показывает кнопку «На экран»; у блока «Практика по уроку» — «Тест в зал».
(function () {
  if (window.__dxBridge) return;
  window.__dxBridge = true;
  var B = window.DeixisBridge;
  if (!B) return;
  // Боковая полоса разделов считает высоту через dvh; в окне WebView это значение бывает неверным (полоса пропадала) — берём свою высоту окна.
  function vh() { document.documentElement.style.setProperty('--dxh', window.innerHeight + 'px'); }
  vh();
  window.addEventListener('resize', vh);
  var st = document.createElement('style');
  st.textContent =
    '.trail{max-height:max(calc(var(--dxh,100vh) - 166px),420px)!important}' +
    '.dx-sel{outline:2px solid #a8733f;outline-offset:3px;border-radius:8px;background:rgba(168,115,63,.09)}' +
    '#dx-go,.dx-test{background:#a8733f;color:#fff;border:0;border-radius:20px;font:700 14px/1 system-ui,sans-serif;padding:11px 16px;box-shadow:0 3px 10px rgba(0,0,0,.3)}' +
    '#dx-go{position:fixed;left:50%;transform:translateX(-50%);bottom:84px;z-index:99999;display:none}' +
    '.dx-test{display:inline-block;margin:8px 0;box-shadow:none}';
  document.head.appendChild(st);
  var go = document.createElement('button');
  go.id = 'dx-go';
  go.textContent = '▶ На экран';
  document.body.appendChild(go);
  var sel = [];
  function route() { return location.hash.replace(/^#/, ''); }
  function clear() { sel.forEach(function (e) { e.classList.remove('dx-sel'); }); sel = []; go.style.display = 'none'; }
  function text(e) { return (e.textContent || '').replace(/\s+/g, ' ').trim(); }
  var STOP = 'H4,.bklex,.lespg,.bklh,SECTION';
  // Слайд — раздел целиком: заголовок H4 и всё под ним до следующего заголовка (длинный раздел зал режет на страницы сам).
  function section(b) {
    var head = b;
    while (head.previousElementSibling && !head.matches('H4') && !head.previousElementSibling.matches('.bklh,.lespg,.bklex')) head = head.previousElementSibling;
    var list = [head];
    for (var n = head.nextElementSibling; n && !n.matches(STOP); n = n.nextElementSibling) list.push(n);
    return list;
  }
  function lines(list) {
    var out = [];
    list.forEach(function (e) {
      if (e.tagName === 'H4') out.push('h|' + text(e));
      else if (e.tagName === 'UL' || e.tagName === 'OL') Array.prototype.forEach.call(e.children, function (li) { out.push('li|' + text(li)); });
      else if (e.classList.contains('tblw')) Array.prototype.forEach.call(e.querySelectorAll('tr'), function (tr) { out.push('li|' + Array.prototype.map.call(tr.children, text).join(' — ')); });
      else if (e.classList.contains('labslot')) return;
      else if (e.tagName === 'P' || e.classList.contains('bins')) out.push('p|' + text(e));
    });
    return out;
  }
  document.addEventListener('click', function (e) {
    if (e.target.closest('#dx-go,.dx-test,a,button,input,select,textarea,.labslot')) return;
    var b = e.target.closest('.bkles.on > p, .bkles.on > ul, .bkles.on > ol, .bkles.on > .bins, .bkles.on > .tblw, .bkles.on > h4');
    if (!b) { clear(); return; }
    var list = section(b);
    var same = sel.length && sel[0] === list[0];
    clear();
    if (same) return;
    sel = list;
    list.forEach(function (x) { x.classList.add('dx-sel'); });
    go.style.display = 'block';
  }, true);
  go.addEventListener('click', function () {
    if (!sel.length) return;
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

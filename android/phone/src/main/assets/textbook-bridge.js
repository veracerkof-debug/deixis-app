// Мост между сайтом учебника и пультом Deixis (вставляется в страницу после загрузки). Сайт не меняется:
// нажатие на раздел урока, упражнение или карточку тренажёра выделяет его и показывает «На экран»; кнопка «Тест» страницы открывает настройку теста и QR.
(function () {
  if (window.__dxBridge) return;
  window.__dxBridge = true;
  var B = window.DeixisBridge;
  if (!B) return;
  // Боковая полоса разделов считает высоту через dvh; в окне WebView это значение бывает неверным (полоса пропадала) — берём свою высоту окна.
  function vh() { document.documentElement.style.setProperty('--dxh', window.innerHeight + 'px'); }
  vh();
  window.addEventListener('resize', vh);
  // Шторки сайта («Куда перейти?», содержание) в окне WebView уезжали вниз за край экрана: после появления сверяем положение с реальной высотой окна и поднимаем.
  function fitSheet(s) {
    var H = window.innerHeight, r = s.getBoundingClientRect();
    s.style.maxHeight = Math.max(H - 24, 200) + 'px';
    r = s.getBoundingClientRect();
    if (r.bottom > H + 1) s.style.bottom = Math.round(r.bottom - H) + 'px';
    else if (r.top >= H - 8) s.style.bottom = '0px';
  }
  new MutationObserver(function (ms) {
    ms.forEach(function (m) {
      m.addedNodes.forEach(function (n) {
        if (n.nodeType === 1 && n.classList.contains('sheet')) {
          fitSheet(n);
          requestAnimationFrame(function () { fitSheet(n); setTimeout(function () { if (n.isConnected) fitSheet(n); }, 250); });
        }
      });
    });
  }).observe(document.body, { childList: true });
  var st = document.createElement('style');
  st.textContent =
    '.trail{max-height:max(calc(var(--dxh,100vh) - 166px),420px)!important}' +
    '.dx-sel{outline:2px solid #a8733f;outline-offset:3px;border-radius:8px;background:rgba(168,115,63,.09)}' +
    '#dx-go{background:#a8733f;color:#fff;border:0;border-radius:20px;font:700 14px/1 system-ui,sans-serif;padding:11px 16px;box-shadow:0 3px 10px rgba(0,0,0,.3)}' +
    '#dx-go{position:fixed;left:50%;transform:translateX(-50%);bottom:84px;z-index:99999;display:none}' +
    '.dx-solve{display:block;margin:4px 0 8px;padding:6px 2px}' +
    // Упражнения: задание и образец мельче и курсивом, текст упражнения крупнее и плотнее; части А), Б) — заметными метками.
    '.clex .task{font-size:14.5px;font-weight:400;font-style:italic;line-height:1.5}' +
    '.clex .bkhelp summary{font-size:14px}' +
    '.clex .bkhelp .body p,.clex .obr{font-size:14.5px;font-style:italic;line-height:1.55}' +
    '.clex .cbody{font-size:19px;font-weight:500;line-height:1.6;color:var(--ink)}' +
    '.dxpart{display:inline-block;min-width:1.7em;text-align:center;font-weight:800;font-style:normal;color:var(--tint,#a8733f);background:color-mix(in srgb,var(--tint,#a8733f) 15%,transparent);border-radius:8px;padding:0 6px;margin-right:6px}' +
    '.dxsp{display:block;height:16px}';
  document.head.appendChild(st);
  // Части упражнения «А) … Б) …» сливались с текстом: после каждого появления страницы метки частей оформляются отдельно и отделяются отступом.
  function markParts() {
    Array.prototype.forEach.call(document.querySelectorAll('.clex .cbody:not([data-dxp])'), function (b) {
      b.setAttribute('data-dxp', '1');
      var h = b.innerHTML, n = h.replace(/(^|<br\s*\/?>)\s*([А-ЕЁ])\)(\s|(?=<br))/g, function (m, pre, l, ws) { return pre + (pre ? '<span class="dxsp"></span>' : '') + '<span class="dxpart">' + l + ')</span>' + (ws ? ' ' : ''); });
      if (n !== h) b.innerHTML = n;
    });
    Array.prototype.forEach.call(document.querySelectorAll('.clex .bkhelp .body p:not([data-dxp]),.clex .obr:not([data-dxp])'), function (b) {
      b.setAttribute('data-dxp', '1');
      var h2 = b.innerHTML, n2 = h2.replace(/(^|[.!?»)] )([А-ЕЁ])\) /g, function (m, pre, l) { return (pre.trim() ? pre.trim() + '<br>' : '') + '<b class="dxpart">' + l + ')</b> '; });
      if (n2 !== h2) b.innerHTML = n2;
    });
  }
  var mpT = 0;
  new MutationObserver(function () { clearTimeout(mpT); mpT = setTimeout(markParts, 120); }).observe(document.body, { childList: true, subtree: true });
  markParts();
  var go = document.createElement('button');
  go.id = 'dx-go';
  go.textContent = '▶ На экран';
  document.body.appendChild(go);
  // Маркер: выделенные в тексте слова — цветной полосой на экран зала (то же слово ещё раз — снять).
  var mk = document.createElement('button');
  mk.id = 'dx-mk';
  mk.textContent = 'Маркер';
  mk.style.cssText = 'position:fixed;left:50%;transform:translateX(-50%);bottom:132px;z-index:99999;display:none;background:#e8c547;color:#3a2a14;border:0;border-radius:20px;font:700 14px/1 system-ui,sans-serif;padding:11px 16px;box-shadow:0 3px 10px rgba(0,0,0,.3)';
  document.body.appendChild(mk);
  function picked() {
    var s = window.getSelection();
    if (!s || s.isCollapsed || !s.rangeCount) return '';
    var n = s.anchorNode && (s.anchorNode.nodeType === 1 ? s.anchorNode : s.anchorNode.parentElement);
    if (!n || !n.closest('.bkles.on, .clex, #trainer')) return '';
    var t = s.toString().replace(/\s+/g, ' ').trim();
    return t.length > 1 ? t : '';
  }
  document.addEventListener('selectionchange', function () { mk.style.display = picked() ? 'block' : 'none'; });
  ['mousedown', 'touchstart'].forEach(function (ev) { mk.addEventListener(ev, function (e) { e.preventDefault(); }, { passive: false }); });
  mk.addEventListener('click', function (e) {
    e.stopPropagation();
    var t = picked();
    if (!t) return;
    B.mark(t);
    window.getSelection().removeAllRanges();
    mk.style.display = 'none';
  });
  var sel = [];
  function hashRoute() { return location.hash.replace(/^#/, ''); }
  function clear() { sel.forEach(function (e) { e.classList.remove('dx-sel'); }); sel = []; go.style.display = 'none'; }
  function text(e) { return (e.textContent || '').replace(/\s+/g, ' ').trim(); }
  // Строка со знаками разметки книги (**жирный**, //курсив//, {ex|пример}, {m|буква}): слова, с которыми работают, выделяются, а не теряются.
  function esc(t) { return t.replace(/([*\/_^{}|\\])/g, '\\$1'); }
  function md(n, noBold) {
    if (n.nodeType === 3) return esc(n.nodeValue.replace(/\s+/g, ' '));
    if (n.nodeType !== 1) return '';
    var inner = Array.prototype.map.call(n.childNodes, function (c) { return md(c, noBold); }).join('');
    if (n.tagName === 'BR') return '\u0002';   // разрыв строки: нужен, чтобы разделить пункты упражнения (А), Б), 1., 2.)
    if (!inner.trim()) return inner;
    var t = n.tagName, c = n.classList;
    if (t === 'BUTTON' || t === 'SCRIPT' || t === 'STYLE') return t === 'BUTTON' ? inner : '';
    if ((t === 'B' || t === 'STRONG') && !noBold) return '**' + inner.trim() + '** ';
    if (t === 'I' || t === 'EM') return '//' + inner.trim() + '// ';
    if (t === 'SUP') return '^^' + inner.trim() + '^^';
    if (c.contains('ex')) return '{ex|' + inner.trim() + '} ';
    if (c.contains('m')) return '{m|' + inner.trim() + '}';
    return inner;
  }
  function mdText(e, noBold, keepBr) {
    var r = md(e, noBold).replace(/\s+/g, ' ').replace(/ ([.,;:!?)»])/g, '$1');
    return (keepBr ? r : r.replace(/\u0002/g, ' ').replace(/\s+/g, ' ')).trim();
  }
  var STOP = 'H4,.bklex,.lespg,.bklh,SECTION';
  // Слайд — раздел целиком: заголовок H4 и всё под ним до следующего заголовка (длинный раздел зал режет на страницы сам).
  function section(b) {
    var head = b;
    while (head.previousElementSibling && !head.matches('H4') && !head.previousElementSibling.matches('.bklh,.lespg,.bklex')) head = head.previousElementSibling;
    var list = [head];
    for (var n = head.nextElementSibling; n && !n.matches(STOP); n = n.nextElementSibling) list.push(n);
    return list;
  }
  // Упражнение «в тетрадь»: номер, задание, образец и текст упражнения (ответы учителя не берутся).
  function exLines(e) {
    var out = [];
    var n = e.querySelector('.cln');
    if (n) out.push('h|' + esc(text(n)));
    Array.prototype.forEach.call(e.children, function (c) {
      if (c.classList.contains('clh') || c.tagName === 'BUTTON' || c.tagName === 'FORM') return;
      if (c.tagName === 'DETAILS') {
        if (c.classList.contains('tkey')) return;
        var s = c.querySelector('summary'), body = c.querySelector('.body');
        if (s && body) out.push('p|' + esc(text(s)) + ': ' + mdText(body));
        return;
      }
      if (c.tagName === 'UL' || c.tagName === 'OL') Array.prototype.forEach.call(c.children, function (li) { out.push('li|' + mdText(li)); });
      // Материал упражнения (слова, с которыми работают) — жирным; задание — обычным шрифтом.
      else if (c.classList.contains('cbody') && text(c)) {
        // Части упражнения (А), Б)) — отдельными заголовками слайда, пункты — отдельными строками.
        mdText(c, true, true).split('\u0002').forEach(function (part) {
          part = part.trim();
          if (!part) return;
          var m = /^([А-ЕЁ])\)\s*(.*)$/.exec(part);
          if (m) { out.push('h|' + m[1] + ')'); if (m[2]) out.push('p|**' + m[2] + '**'); } else out.push('p|**' + part + '**');
        });
      }
      else if (text(c)) out.push('p|' + mdText(c));
    });
    return out;
  }
  function cardLines(e) {
    var out = [], t = e.querySelector('.ty'), w = e.querySelector('.word');
    if (t) out.push('h|' + esc(text(t)));
    if (w) out.push('p|**' + mdText(w, true) + '**');
    Array.prototype.forEach.call(e.querySelectorAll('.opt'), function (o) { out.push('li|' + esc(text(o))); });
    return out;
  }
  function lines(list) {
    if (list[0].classList.contains('clex')) return exLines(list[0]);
    if (list[0].classList.contains('card')) return cardLines(list[0]);
    var out = [];
    list.forEach(function (e) {
      if (e.tagName === 'H4') out.push('h|' + esc(text(e)));
      else if (e.tagName === 'UL' || e.tagName === 'OL') Array.prototype.forEach.call(e.children, function (li) { out.push('li|' + mdText(li)); });
      else if (e.classList.contains('tblw')) Array.prototype.forEach.call(e.querySelectorAll('tr'), function (tr) { out.push('li|' + Array.prototype.map.call(tr.children, function (x) { return mdText(x); }).join(' — ')); });
      else if (e.classList.contains('labslot')) return;
      else if (e.tagName === 'P' || e.classList.contains('bins')) out.push('p|' + mdText(e));
    });
    return out;
  }
  document.addEventListener('click', function (e) {
    if (e.target.closest('#dx-go,#dx-mk,a,button,input,select,textarea,.labslot,summary')) return;
    var b = e.target.closest('.bkles.on > p, .bkles.on > ul, .bkles.on > ol, .bkles.on > .bins, .bkles.on > .tblw, .bkles.on > h4');
    var ex = !b && e.target.closest('.clex');
    var card = !b && !ex && e.target.closest('#trainer .card');
    if (!b && !ex && !card) { clear(); return; }
    var list = ex || card ? [ex || card] : section(b);
    var same = sel.length && sel[0] === list[0];
    if (same) { B.show(hashRoute(), JSON.stringify(lines(sel))); return; }   // второе касание того же места — сразу на экран
    clear();
    sel = list;
    list.forEach(function (x) { x.classList.add('dx-sel'); });
    go.style.display = 'block';
  }, true);
  go.addEventListener('click', function () {
    if (!sel.length) return;
    B.show(hashRoute(), JSON.stringify(lines(sel)));
  });
  window.addEventListener('hashchange', clear);
  // ---- тесты: параметры и QR вместо прохождения на телефоне ----
  function plain(h) { var d = document.createElement('div'); d.innerHTML = String(h == null ? '' : h); return (d.textContent || '').replace(/\s+/g, ' ').trim(); }
  function gap(t) { return plain(t).replace(/_/g, '…'); }
  var qn = 0;
  function qid() { return 'q' + (++qn); }
  function opts(list, ok) {
    return list.map(function (o, i) { return { id: 'o' + i, text: plain(o), correct: ok(o) }; });
  }
  function pick1(a) { return a[Math.floor(Math.random() * a.length)]; }
  function shuf(a) { a = a.slice(); for (var i = a.length - 1; i > 0; i--) { var j = Math.floor(Math.random() * (i + 1)), t = a[i]; a[i] = a[j]; a[j] = t; } return a; }
  // То же, что tBuild страницы (сама функция снаружи недоступна): вопрос из «слота» банка тестов.
  function tBuild(s) {
    var it = s.items ? pick1(s.items) : { a: s.a, why: s.why };
    if (Array.isArray(it)) it = { w: it[0], a: it[1], why: it[2] };
    var q = pick1(s.q), inl = q.indexOf('{w}') >= 0;
    var Bq = { k: s.k, text: q.replace('{w}', it.w || '').replace('{x}', it.x || ''), w: inl ? null : (it.w || null), a: it.a, why: it.why || s.why || '' };
    if (s.k === 'one') { var all = it.o || s.o, n = s.n || all.length; Bq.opts = shuf([Bq.a].concat(shuf(all.filter(function (x) { return x !== Bq.a; })).slice(0, n - 1))); }
    if (s.k === 'many') Bq.opts = shuf(it.o || s.o);
    if (s.k === 'sort') { Bq.cats = s.cats; Bq.items = shuf(s.items).slice(0, s.n || 6); }
    return Bq;
  }
  // Вопрос страницы (результат tBuild) → вопрос Deixis; null — если не получилось.
  function convert(B) {
    var text = gap(B.text) + (B.w ? '\n' + gap(B.w) : '');
    var why = plain(B.why);
    var base = { id: qid(), text: text, explanation: why };
    if (B.k === 'one') return [Object.assign(base, { type: 'single', options: opts(B.opts, function (o) { return o === B.a; }) })];
    if (B.k === 'many') return [Object.assign(base, { type: 'multiple', options: opts(B.opts, function (o) { return B.a.indexOf(o) >= 0; }) })];
    if (B.k === 'type') return [Object.assign(base, { type: 'input', accepted: (Array.isArray(B.a) ? B.a : [B.a]).map(plain) })];
    if (B.k === 'sort') {
      return B.items.slice(0, 3).map(function (it) {
        return { id: qid(), type: 'single', text: gap(B.text) + '\n' + gap(it[0]), explanation: why, options: opts(B.cats, function (c) { return c === it[1]; }) };
      });
    }
    return [];
  }
  // Все вопросы теста урока (или итогового) из банка самой страницы: у каждого слота несколько вариантов.
  function quiz(chId, key) {
    var c = window.__T && window.__T.CHAPTERS && window.__T.CHAPTERS[chId];
    if (!c || !c.tests) return null;
    var slots = key === 'final' ? c.tests : c.tests.filter(function (s) { return s.l === +key; });
    var out = [], seen = {};
    slots.forEach(function (s) {
      var tries = s.items ? Math.min(s.items.length, 3) : 1;
      for (var i = 0; i < tries; i++) {
        var qs = [];
        try { qs = convert(tBuild(s)); } catch (e) { qs = []; }
        qs.forEach(function (q) { if (!seen[q.text]) { seen[q.text] = 1; out.push(q); } });
      }
    });
    if (!out.length) return null;
    var title = (key === 'final' ? 'Итоговый тест' : 'Тест по уроку ' + key) + ' · ' + c.t;
    return { format: 'deixis-quiz', version: 1, title: title, language: 'ru', questions: out };
  }
  var bypass = false;
  document.addEventListener('click', function (e) {
    var b = e.target.closest('[data-tsgo]');
    if (!b || bypass || b.hasAttribute('data-tscont')) return;
    var q = null;
    try { var m = location.hash.match(/^#ch-([a-z0-9_]+)/); q = m ? quiz(m[1], b.dataset.tsgo) : null; } catch (err) { q = null; }
    if (!q) return;   // вопросов не собрать — пусть тест идёт на телефоне, как на сайте
    e.preventDefault(); e.stopImmediatePropagation();
    B.test(location.hash.replace(/^#/, ''), JSON.stringify(q));
  }, true);
  // Рядом с «Тест» — «Решить здесь» (пройти на этом телефоне, как на сайте).
  function solveButtons() {
    Array.prototype.forEach.call(document.querySelectorAll('[data-tsgo]:not([data-tscont])'), function (b) {
      var nx = b.nextElementSibling;
      if (nx && nx.classList.contains('dx-solve')) return;
      if (!b.classList.contains('pbtn')) return;
      var s = document.createElement('button');
      s.className = 'dx-solve linkbtn';
      s.textContent = 'Решить здесь';
      s.addEventListener('click', function (ev) { ev.stopPropagation(); bypass = true; try { b.click(); } finally { bypass = false; } });
      b.insertAdjacentElement('afterend', s);
    });
  }
  setInterval(solveButtons, 700);
})();

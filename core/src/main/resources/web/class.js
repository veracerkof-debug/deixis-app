/* Веб-клиент «Класса» для учеников без приложения (iPhone, Safari). Страницу отдаёт телефон учителя по его кнопке
 * «Открыть класс»; всё общение — только с ним (/api/class/...). Без внешних адресов, без аналитики, без cookie.
 * Верных ответов здесь нет до ответа ученика: их присылает учитель вместе с результатом. */
(function () {
  'use strict';

  // ——— Строки: ru (основной), uz (латиница), en. Язык — по браузеру, ?lang=ru|uz|en меняет. Без «ты» и «вы». ———
  var I18N = {
    ru: {
      title: 'Класс', code: 'Код класса', name: 'Имя', join: 'Войти в класс', nick: 'Ник', save: 'Сохранить', leave: 'Выйти',
      waiting: 'Ждём задание от учителя', send: 'Ответить', next: 'Дальше', right: 'Верно', wrong: 'Неверно', late: 'Время вышло',
      stale: 'Ответ не принят', hidden: 'Ответ принят', question: 'Вопрос {0} из {1}', attempt: 'Попытка {0}', sec: '{0} с',
      result: 'Результат: {0} % ({1} из {2})', passed: 'Зачтено', failed: 'Не зачтено', left: 'Осталось попыток: {0}', again: 'Пройти заново',
      typeAnswer: 'Ответ', fillHint: 'Слово {0}', orderHint: 'Порядок: нажимать варианты по очереди', reset: 'Сбросить',
      matchHint: 'Нажать слева, затем справа', correctIs: 'Верно: {0}', nickByTeacher: 'Ник задан учителем', nickLocked: 'Смена ника закрыта',
      nickBad: 'Ник: от 1 до 24 знаков', fair: 'У каждого свой порядок вопросов и вариантов ответа.', fairQ: 'У каждого свой порядок вопросов.',
      fairO: 'У каждого свой порядок вариантов ответа.', book: 'Учебник', view: 'Смотреть показ',
      e_bad_code: 'Неверный код', e_locked: 'Слишком много попыток. Подождать минуту.', e_bad_name: 'Нужно имя', e_name_taken: 'Такое имя уже занято',
      e_full: 'Класс заполнен', e_closed: 'Класс закрыт', e_kicked: 'Учитель закрыл вход с этого устройства', e_bad_device: 'Устройство не подходит',
      e_net: 'Нет связи с учителем', removed: 'Исключён из класса',
    },
    uz: {
      title: 'Sinf', code: 'Sinf kodi', name: 'Ism', join: 'Sinfga kirish', nick: 'Nik', save: 'Saqlash', leave: 'Chiqish',
      waiting: 'O‘qituvchidan topshiriq kutilmoqda', send: 'Javob berish', next: 'Keyingisi', right: 'To‘g‘ri', wrong: 'Noto‘g‘ri', late: 'Vaqt tugadi',
      stale: 'Javob qabul qilinmadi', hidden: 'Javob qabul qilindi', question: '{0}-savol, jami {1}', attempt: '{0}-urinish', sec: '{0} s',
      result: 'Natija: {0} % ({1} / {2})', passed: 'Qabul qilindi', failed: 'Qabul qilinmadi', left: 'Qolgan urinishlar: {0}', again: 'Qayta o‘tish',
      typeAnswer: 'Javob', fillHint: '{0}-so‘z', orderHint: 'Tartib: variantlarni navbat bilan bosish', reset: 'Tozalash',
      matchHint: 'Avval chapni, keyin o‘ngni bosish', correctIs: 'To‘g‘ri: {0}', nickByTeacher: 'Nikni o‘qituvchi bergan', nickLocked: 'Nikni almashtirish yopiq',
      nickBad: 'Nik: 1–24 belgi', fair: 'Har kimda savollar va javoblar tartibi o‘zgacha.', fairQ: 'Har kimda savollar tartibi o‘zgacha.',
      fairO: 'Har kimda javob variantlari tartibi o‘zgacha.', book: 'Darslik', view: 'Namoyishni ko‘rish',
      e_bad_code: 'Noto‘g‘ri kod', e_locked: 'Urinishlar juda ko‘p. Bir daqiqa kutish kerak.', e_bad_name: 'Ism kerak', e_name_taken: 'Bu ism band',
      e_full: 'Sinf to‘la', e_closed: 'Sinf yopilgan', e_kicked: 'O‘qituvchi bu qurilmadan kirishni yopgan', e_bad_device: 'Qurilma mos emas',
      e_net: 'O‘qituvchi bilan aloqa yo‘q', removed: 'Sinfdan chiqarildi',
    },
    en: {
      title: 'Class', code: 'Class code', name: 'Name', join: 'Join class', nick: 'Nick', save: 'Save', leave: 'Leave',
      waiting: 'Waiting for the teacher', send: 'Answer', next: 'Next', right: 'Correct', wrong: 'Incorrect', late: 'Time is up',
      stale: 'Answer not accepted', hidden: 'Answer accepted', question: 'Question {0} of {1}', attempt: 'Attempt {0}', sec: '{0} s',
      result: 'Result: {0} % ({1} of {2})', passed: 'Passed', failed: 'Not passed', left: 'Attempts left: {0}', again: 'Try again',
      typeAnswer: 'Answer', fillHint: 'Word {0}', orderHint: 'Order: tap the options in turn', reset: 'Reset',
      matchHint: 'Tap left, then right', correctIs: 'Correct: {0}', nickByTeacher: 'Nick set by teacher', nickLocked: 'Nick changes are locked',
      nickBad: 'Nick: 1 to 24 characters', fair: 'Everyone gets their own order of questions and answer options.', fairQ: 'Everyone gets their own order of questions.',
      fairO: 'Everyone gets their own order of answer options.', book: 'Textbook', view: 'Watch the show',
      e_bad_code: 'Wrong code', e_locked: 'Too many tries. Wait a minute.', e_bad_name: 'A name is needed', e_name_taken: 'That name is taken',
      e_full: 'The class is full', e_closed: 'The class is closed', e_kicked: 'The teacher closed entry from this device', e_bad_device: 'This device cannot join',
      e_net: 'No connection to the teacher', removed: 'Removed from the class',
    },
  };

  function pickLang() {
    var m = /[?&]lang=(ru|uz|en)\b/.exec(location.search);
    var l = m ? m[1] : String(navigator.language || 'ru').slice(0, 2).toLowerCase();
    return I18N[l] ? l : 'ru';
  }
  var LANG = pickLang();
  document.documentElement.lang = LANG;
  function t(key) {
    var s = (I18N[LANG][key] !== undefined ? I18N[LANG][key] : I18N.ru[key]);
    if (s === undefined) return key;
    for (var i = 1; i < arguments.length; i++) s = s.replace('{' + (i - 1) + '}', arguments[i]);
    return s;
  }
  document.title = 'Deixis · ' + t('title');

  // ——— Хранилище: браузер может его не дать (приватный режим) — страница живёт и без него ———
  function store(kind, key, val) {
    try {
      var st = kind === 'local' ? window.localStorage : window.sessionStorage;
      if (val === undefined) return st.getItem(key);
      st.setItem(key, val);
    } catch (e) { /* без хранилища */ }
    return null;
  }
  function rid() {
    var a = new Uint8Array(16);
    if (window.crypto && crypto.getRandomValues) crypto.getRandomValues(a);
    else for (var i = 0; i < a.length; i++) a[i] = Math.floor(Math.random() * 256);
    var s = '';
    for (var j = 0; j < a.length; j++) s += ('0' + a[j].toString(16)).slice(-2);
    return 'web-' + s;
  }

  var S = {
    deviceId: store('local', 'deixis.class.device') || '', name: store('local', 'deixis.class.name') || '',
    code: '', key: store('session', 'deixis.class.key') || '', joined: false, nameByTeacher: false, namesLocked: false,
    fair: '', info: { book: false, view: null }, polls: 0, timer: 0, poller: 0, error: '',
  };
  if (!S.deviceId) { S.deviceId = rid(); store('local', 'deixis.class.device', S.deviceId); }
  S.code = (/[?&]code=(\d{6})\b/.exec(location.search) || [0, ''])[1];

  // ——— Сеть: только к телефону учителя, который отдал страницу ———
  function api(path, body) {
    var opt = body === undefined ? { method: 'GET' } : { method: 'POST', body: JSON.stringify(body) };
    return fetch(path, opt).then(function (r) {
      if (r.status === 204) return { status: 204, json: null };
      return r.text().then(function (txt) {
        var j = null;
        try { j = txt ? JSON.parse(txt) : null; } catch (e) { j = null; }
        return { status: r.status, json: j };
      });
    }).catch(function () { return null; });
  }

  // ——— Построение страницы: только textContent, данные учителя в разметку не попадают ———
  function h(tag, props, kids) {
    var el = document.createElement(tag);
    if (props) for (var k in props) {
      if (k === 'class') el.className = props[k];
      else if (k === 'text') el.textContent = props[k];
      else if (k.slice(0, 2) === 'on') el.addEventListener(k.slice(2), props[k]);
      else if (props[k] !== false && props[k] !== null && props[k] !== undefined) el.setAttribute(k, props[k] === true ? '' : props[k]);
    }
    (kids || []).forEach(function (c) { if (c) el.appendChild(typeof c === 'string' ? document.createTextNode(c) : c); });
    return el;
  }
  var app = document.getElementById('app');
  function show(nodes) {
    app.textContent = '';
    nodes.forEach(function (n) { if (n) app.appendChild(n); });
    var links = [];
    if (S.info.book) links.push(h('a', { href: '/class/book', text: t('book') }));
    if (S.info.view) links.push(h('a', { href: S.info.view, text: t('view') }));
    if (links.length) app.appendChild(h('div', { class: 'links' }, links));
  }
  function stopTimers() { clearInterval(S.timer); clearTimeout(S.poller); S.timer = 0; S.poller = 0; }

  // ——— Вход ———
  function viewJoin() {
    stopTimers();
    var code = h('input', { type: 'tel', inputmode: 'numeric', maxlength: '6', autocomplete: 'off', id: 'code', value: S.code, 'aria-label': t('code') });
    var name = h('input', { type: 'text', maxlength: '40', autocomplete: 'nickname', id: 'name', value: S.name, 'aria-label': t('name') });
    var err = h('p', { class: 'err', role: 'alert', text: S.error });
    var go = h('button', { class: 'primary', text: t('join'), onclick: function () {
      S.code = code.value.trim(); S.name = name.value.trim();
      store('local', 'deixis.class.name', S.name);
      go.disabled = true;
      doJoin().then(function (ok) { if (!ok) { go.disabled = false; viewJoin(); } });
    } });
    show([h('h1', { text: t('title') }), h('label', { 'for': 'code', text: t('code') }), code, h('label', { 'for': 'name', text: t('name') }), name, err, go]);
  }

  function errText(code) { return t('e_' + code) === 'e_' + code ? code : t('e_' + code); }

  function doJoin() {
    return api('/api/class/join', { code: S.code, deviceId: S.deviceId, name: S.name }).then(function (r) {
      if (!r || r.status !== 200 || !r.json) { S.error = t('e_net'); return false; }
      var j = r.json;
      if (j.type === 'error') { S.error = errText(j.code); if (j.code === 'kicked' || j.code === 'closed') viewEnd(S.error); return j.code === 'kicked' || j.code === 'closed'; }
      S.error = ''; S.joined = true; S.key = j.key; S.name = j.name; S.nameByTeacher = !!j.nameByTeacher;
      store('local', 'deixis.class.name', S.name); store('session', 'deixis.class.key', S.key);
      S.fair = j.shuffledQuestions && j.shuffledOptions ? t('fair') : j.shuffledQuestions ? t('fairQ') : j.shuffledOptions ? t('fairO') : '';
      loadInfo(); S.polls = 0; poll();
      return true;
    });
  }

  function loadInfo() {
    api('/api/class/info').then(function (r) { if (r && r.status === 200 && r.json) S.info = { book: !!r.json.book, view: r.json.view || null }; });
  }

  function viewEnd(text) {
    stopTimers(); S.joined = false; S.key = ''; store('session', 'deixis.class.key', '');
    show([h('h1', { text: t('title') }), h('div', { class: 'msg', role: 'alert', text: text })]);
  }

  // ——— Опрос учителя: вопрос, ожидание, итог ———
  function poll() {
    clearTimeout(S.poller);
    if (!S.joined) return;
    S.polls++;
    if (S.polls % 4 === 0) refreshMe();
    api('/api/class/question', { deviceId: S.deviceId, key: S.key }).then(function (r) {
      if (!S.joined) return;
      if (!r || r.status !== 200 || !r.json) { S.poller = setTimeout(poll, 3000); return; }
      var q = r.json;
      if (q.type === 'question') return viewAsk(q);
      if (q.type === 'done') return viewDone(q);
      if (q.type === 'error') return recover(q.code);
      viewWait();
      S.poller = setTimeout(poll, 2000);
    });
  }

  function recover(code) {
    // Ключ умер (исключили, учитель перезапустил класс): пробуем войти заново тем же именем; закрытый вход — конец.
    if (code === 'closed') return viewEnd(t('e_closed'));
    api('/api/class/join', { code: S.code, deviceId: S.deviceId, name: S.name }).then(function (r) {
      var j = r && r.json;
      if (j && j.type === 'joined') { S.key = j.key; store('session', 'deixis.class.key', S.key); S.poller = setTimeout(poll, 500); }
      else if (j && j.type === 'error' && j.code === 'kicked') viewEnd(t('removed'));
      else if (j && j.type === 'error') viewEnd(errText(j.code));
      else S.poller = setTimeout(poll, 3000);
    });
  }

  function refreshMe() {
    api('/api/class/me', { deviceId: S.deviceId, key: S.key }).then(function (r) {
      var m = r && r.json;
      if (!m || m.error) return;
      S.name = m.name; S.nameByTeacher = !!m.byTeacher; S.namesLocked = !!m.namesLocked;
      var el = document.getElementById('nick');
      if (el && document.activeElement !== el) el.value = S.name;
    });
  }

  function nickBox() {
    var locked = S.nameByTeacher || S.namesLocked;
    var inp = h('input', { type: 'text', id: 'nick', maxlength: '24', value: S.name, disabled: locked, 'aria-label': t('nick') });
    var msg = h('p', { class: 'sm l2', text: S.nameByTeacher ? t('nickByTeacher') : S.namesLocked ? t('nickLocked') : '' });
    var btn = h('button', { text: t('save'), disabled: locked, onclick: function () {
      api('/api/class/nick', { deviceId: S.deviceId, key: S.key, name: inp.value }).then(function (r) {
        var m = r && r.json;
        if (!m) { msg.textContent = t('e_net'); return; }
        if (m.error) { msg.textContent = m.error === 'bad_name' ? t('nickBad') : t('nickLocked'); return; }
        S.name = m.name; inp.value = m.name; store('local', 'deixis.class.name', S.name); msg.textContent = '';
      });
    } });
    return h('div', null, [h('label', { 'for': 'nick', text: t('nick') }), h('div', { class: 'row' }, [inp, btn]), msg]);
  }

  function viewWait() {
    show([h('h1', { text: t('title') }), h('div', { class: 'msg', text: t('waiting') }), S.fair ? h('p', { class: 'sm l2', text: S.fair }) : null, nickBox(),
      h('button', { text: t('leave'), onclick: leave })]);
  }

  function leave() { stopTimers(); S.joined = false; S.key = ''; store('session', 'deixis.class.key', ''); S.error = ''; viewJoin(); }

  function viewDone(d) {
    stopTimers();
    var kids = [h('h1', { text: t('result', d.percent, d.earned, d.max) })];
    if (d.passed !== null && d.passed !== undefined) kids.push(h('p', { class: 'verdict ' + (d.passed ? 'ok' : 'bad'), text: d.passed ? t('passed') : t('failed') }));
    kids.push(h('p', { class: 'l2', text: t('attempt', d.attempt) + ' · ' + t('left', d.attemptsLeft) }));
    if (d.attemptsLeft > 0) kids.push(h('button', { class: 'primary', text: t('again'), onclick: function () { doJoin(); } }));
    kids.push(h('button', { text: t('leave'), onclick: leave }));
    show(kids);
  }

  // ——— Вопрос ———
  function viewAsk(q) {
    stopTimers();
    var endAt = Date.now() + q.remainingMs;
    var picked = [];
    var sent = false;
    var kind = q.kind === 'poll' ? 'single' : q.kind;
    var texts = {};
    q.options.forEach(function (o) { texts[o.id] = o.text; });
    q.lefts.forEach(function (o) { texts[o.id] = o.text; });

    var clock = h('span', { class: 'l2' });
    var bar = h('i');
    var barBox = h('div', { class: 'bar', role: 'presentation' }, [bar]);
    var body = h('div');
    var sendBtn = null;

    function finish(choices) {
      if (sent) return;
      sent = true;
      Array.prototype.forEach.call(app.querySelectorAll('button,input'), function (b) { b.disabled = true; });
      api('/api/class/answer', { deviceId: S.deviceId, key: S.key, token: q.token, choices: choices }).then(function (r) {
        if (!r || r.status !== 200 || !r.json) { sent = false; Array.prototype.forEach.call(app.querySelectorAll('button,input'), function (b) { b.disabled = false; }); return; }
        viewReply(r.json, q, texts);
      });
    }
    function setSend(on) { if (sendBtn) sendBtn.disabled = !on || sent; }
    function makeSend(fn, enabled) {
      sendBtn = h('button', { class: 'primary', text: t('send'), disabled: !enabled, onclick: fn });
      return sendBtn;
    }

    function optButton(o, on, click) {
      return h('button', { class: 'opt' + (on ? ' on' : ''), 'aria-pressed': on ? 'true' : 'false', onclick: click }, [h('span', { class: 'mk', text: o.mark }), h('span', { text: o.text })]);
    }

    function drawChoice() {
      body.textContent = '';
      q.options.forEach(function (o) {
        var on = picked.indexOf(o.id) >= 0;
        body.appendChild(optButton(o, on, function () {
          if (sent) return;
          if (kind === 'multiple') { picked = on ? picked.filter(function (x) { return x !== o.id; }) : picked.concat([o.id]); drawChoice(); }
          else finish([o.id]);
        }));
      });
      if (kind === 'multiple') body.appendChild(makeSend(function () { finish(picked); }, picked.length > 0));
    }
    function drawOrder() {
      body.textContent = '';
      body.appendChild(h('p', { class: 'sm l2', text: t('orderHint') }));
      q.options.forEach(function (o) {
        var pos = picked.indexOf(o.id);
        body.appendChild(optButton({ mark: pos >= 0 ? String(pos + 1) : o.mark, text: o.text }, pos >= 0, function () { if (!sent && pos < 0) { picked.push(o.id); drawOrder(); } }));
      });
      body.appendChild(h('button', { text: t('reset'), disabled: !picked.length, onclick: function () { picked = []; drawOrder(); } }));
      body.appendChild(makeSend(function () { finish(picked); }, picked.length === q.options.length));
    }
    function drawMatch() {
      body.textContent = '';
      body.appendChild(h('p', { class: 'sm l2', text: t('matchHint') }));
      var usedL = {}, usedR = {};
      picked.forEach(function (p) { usedL[p.split('=')[0]] = p.split('=')[1]; usedR[p.split('=')[1]] = p.split('=')[0]; });
      var pending = body._left || null;
      var colL = h('div'), colR = h('div');
      q.lefts.forEach(function (l) {
        var mate = usedL[l.id];
        var shownMark = mate ? q.options.filter(function (o) { return o.id === mate; })[0].mark : '';
        colL.appendChild(optButton({ mark: shownMark || l.mark, text: l.text }, pending === l.id || !!mate, function () { if (!sent && !mate) { body._left = l.id; drawMatch(); } }));
      });
      q.options.forEach(function (o) {
        var mate = usedR[o.id];
        colR.appendChild(optButton({ mark: o.mark, text: o.text }, !!mate, function () {
          if (sent || mate || !pending) return;
          picked.push(pending + '=' + o.id); body._left = null; drawMatch();
        }));
      });
      body.appendChild(h('div', { class: 'pair' }, [colL, colR]));
      body.appendChild(h('button', { text: t('reset'), disabled: !picked.length, onclick: function () { picked = []; body._left = null; drawMatch(); } }));
      body.appendChild(makeSend(function () { finish(picked); }, picked.length === q.lefts.length));
    }
    function drawFill() {
      body.textContent = '';
      var inputs = [];
      for (var i = 0; i < q.blanks; i++) {
        var inp = h('input', { type: 'text', maxlength: '40', autocomplete: 'off', autocapitalize: 'none', 'aria-label': t('fillHint', i + 1), placeholder: t('fillHint', i + 1), 'class': 'blank' });
        inputs.push(inp); body.appendChild(inp);
      }
      body.appendChild(makeSend(function () {
        var out = [];
        inputs.forEach(function (x, idx) { var w = x.value.trim(); if (w) out.push(idx + '=' + w); });
        if (out.length) finish(out);
      }, true));
    }
    function drawInput() {
      body.textContent = '';
      var inp = h('input', { type: 'text', maxlength: '120', autocomplete: 'off', autocapitalize: 'none', 'aria-label': t('typeAnswer'), placeholder: t('typeAnswer') });
      body.appendChild(inp);
      body.appendChild(makeSend(function () { var v = inp.value.trim(); if (v) finish([v]); }, true));
    }

    if (kind === 'order') drawOrder();
    else if (kind === 'match') drawMatch();
    else if (kind === 'fill') drawFill();
    else if (kind === 'input') drawInput();
    else drawChoice();

    show([h('div', { class: 'row' }, [h('span', { class: 'l2', text: t('question', q.index + 1, q.total) }), clock]), barBox, h('div', { class: 'q', text: q.text }), body]);

    function tick() {
      var left = Math.max(0, endAt - Date.now());
      clock.textContent = t('sec', Math.ceil(left / 1000));
      bar.style.width = (q.totalMs ? Math.min(100, left * 100 / q.totalMs) : 0) + '%';
      barBox.className = 'bar' + (left < 10000 ? ' low' : '');
      if (left <= 0) {
        clearInterval(S.timer); S.timer = 0;
        // Срок вышел: ответ уже не примут. Следующий вопрос — после запаса сети, когда учитель закроет этот.
        if (!sent) { sent = true; Array.prototype.forEach.call(app.querySelectorAll('button,input'), function (b) { b.disabled = true; }); }
        S.poller = setTimeout(poll, 1800);
      }
    }
    tick();
    S.timer = setInterval(tick, 250);
  }

  function viewReply(res, q, texts) {
    stopTimers();
    var kids = [];
    if (res.type === 'error') {
      kids.push(h('p', { class: 'verdict bad', text: res.code === 'late' ? t('late') : t('stale') }));
    } else if (!res.revealed) {
      kids.push(h('p', { class: 'verdict', text: t('hidden') }));
    } else {
      kids.push(h('p', { class: 'verdict ' + (res.correct ? 'ok' : 'bad'), text: res.correct ? t('right') : t('wrong') }));
      if (!res.correct && res.correctChoices && res.correctChoices.length) {
        kids.push(h('p', { text: t('correctIs', res.correctChoices.map(function (id) { return texts[id] || id; }).join(q.kind === 'order' ? ' → ' : ', ')) }));
      }
      if (!res.correct && res.solution && res.solution.length) kids.push(h('p', { text: t('correctIs', res.solution.join('; ')) }));
      if (res.explanation) kids.push(h('p', { class: 'l2', text: res.explanation }));
    }
    kids.push(h('button', { class: 'primary', text: t('next'), onclick: function () { viewWait(); poll(); } }));
    show(kids);
  }

  // ——— Выход из страницы во время вопроса попадает в журнал учителя (решает он сам, был ли вопрос открыт) ———
  document.addEventListener('visibilitychange', function () {
    if (!S.joined || !S.key) return;
    api('/api/class/events', { deviceId: S.deviceId, key: S.key, kind: document.hidden ? 'left_app' : 'returned' });
  });

  // ——— Старт: если в этой вкладке уже входили — продолжаем без новой попытки ———
  if (S.key && S.code === '') {
    S.joined = true;
    api('/api/class/me', { deviceId: S.deviceId, key: S.key }).then(function (r) {
      var m = r && r.json;
      if (m && !m.error) { S.name = m.name; S.nameByTeacher = !!m.byTeacher; S.namesLocked = !!m.namesLocked; loadInfo(); poll(); }
      else { S.joined = false; S.key = ''; viewJoin(); }
    });
    viewWait();
  } else {
    viewJoin();
    loadInfo();
  }
})();

#!/usr/bin/env node
/*
 * Выгрузка учебника «Интерактивный русский» (репозиторий interactive.russian) в формат книги Deixis (*.deixis-book.json).
 *
 *   node tools/book/textbook-export.js <папка-учебника> <выходной.json> [--chapters nn,prichastie] [--id ID] [--title "Название"]
 *
 * Читает данные учебника его же загрузчиком (tools/lib/course.js) и главы (lessons/bank/classic/index) в песочнице vm;
 * HTML теории переводит в блоки формата (docs/book/FORMAT.md). Ничего не меняет в учебнике. Только встроенные модули Node.
 */
'use strict';
const fs = require('fs'), path = require('path'), vm = require('vm');

const args = process.argv.slice(2);
const opt = n => { const i = args.indexOf('--' + n); return i >= 0 ? args[i + 1] : null; };
const pos = args.filter((a, i) => !a.startsWith('--') && !(i > 0 && args[i - 1].startsWith('--')));
if (pos.length < 2) { console.error('Использование: textbook-export.js <папка-учебника> <выход.json> [--chapters a,b] [--id ID] [--title T]'); process.exit(2); }
const ROOT = path.resolve(pos[0]), OUT = path.resolve(pos[1]);
const only = opt('chapters') ? opt('chapters').split(',') : null;
const course = require(path.join(ROOT, 'tools/lib/course.js')).load();

// ——— HTML → дерево (словарь учебника узкий: h4 p ul ol li b i u sup span div table… button br) ———
const VOID = new Set(['br', 'hr', 'img']);
function parseHtml(src) {
  const root = { tag: '#root', attrs: {}, kids: [] }, stack = [root];
  const re = /<!--[\s\S]*?-->|<\/([a-zA-Z0-9]+)\s*>|<([a-zA-Z0-9]+)((?:\s+[a-zA-Z_:][-a-zA-Z0-9_:.]*(?:\s*=\s*(?:"[^"]*"|'[^']*'|[^\s>]+))?)*)\s*(\/?)>|([^<]+)|(<)/g;
  let m;
  while ((m = re.exec(src))) {
    const top = stack[stack.length - 1];
    if (m[1]) { const t = m[1].toLowerCase(); for (let i = stack.length - 1; i > 0; i--) if (stack[i].tag === t) { stack.length = i; break; } }
    else if (m[2]) {
      const attrs = {}; (m[3] || '').replace(/([a-zA-Z_:][-a-zA-Z0-9_:.]*)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+)))?/g, (_, k, a, b, c) => { attrs[k] = a ?? b ?? c ?? ''; });
      const node = { tag: m[2].toLowerCase(), attrs, kids: [] };
      top.kids.push(node);
      if (!m[4] && !VOID.has(node.tag)) stack.push(node);
    } else if (m[5] !== undefined) top.kids.push({ tag: '#text', text: ent(m[5]) });
    else if (m[6]) top.kids.push({ tag: '#text', text: '<' });
  }
  return root;
}
const ent = s => s.replace(/&nbsp;/g, ' ').replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&quot;/g, '"').replace(/&#39;/g, "'").replace(/&amp;/g, '&');
const cls = n => (n.attrs && n.attrs.class ? n.attrs.class.split(/\s+/) : []);
const has = (n, c) => cls(n).includes(c);

// ——— Строка с разметкой формата ———
const esc = s => s.replace(/([\\{}*_^])/g, '\\$1').replace(/\/(?=\/)/g, '\\/');
const stats = { labs: {}, dropped: {}, termsUsed: new Set() };
function inline(nodes, wrap) {
  let out = '';
  for (const n of nodes) {
    if (n.tag === '#text') {
      const t = n.text.replace(/\{\{lab:\w+\}\}/g, '').replace(/\s+/g, ' ');
      // Термины [[id|слово]]: id остаётся как есть (в нём бывает «_»), экранируется только показанное слово.
      let last = 0, m2; const re2 = /\[\[([\w]+)\|([^\]]+)\]\]/g;
      while ((m2 = re2.exec(t))) { stats.termsUsed.add(m2[1]); out += esc(t.slice(last, m2.index)) + '{term|' + m2[1] + '|' + esc(m2[2]) + '}'; last = re2.lastIndex; }
      out += esc(t.slice(last));
      continue;
    }
    const inner = () => inline(n.kids, wrap);
    switch (n.tag) {
      case 'b': case 'strong': { const s = inner(); out += has(n, 'm') ? '{m|' + s + '}' : (s.trim() ? '**' + s + '**' : s); break; }
      case 'i': case 'em': { const s = inner(); out += s.trim() ? '//' + s + '//' : s; break; }
      case 'u': { const s = inner(); out += s.trim() ? '__' + s + '__' : s; break; }
      case 'sup': out += '^^' + inner() + '^^'; break;
      case 'br': out += '\\n'.replace('\\n', '\n'); break;
      case 'span': { const s = inner(); out += has(n, 'ex') ? '{ex|' + s + '}' : s; break; }
      case 'button': { const s = inner(); const go = n.attrs['data-ojump2'] || n.attrs['data-ch']; out += go ? '{go|' + go + '|' + s + '}' : s; break; }
      case 'a': out += inner(); break;
      default: stats.dropped[n.tag] = (stats.dropped[n.tag] || 0) + 1; out += inner();
    }
  }
  return out.replace(/\{ex\|\}/g, '').replace(/ {2,}/g, ' ');
}
const trimInline = s => s.replace(/^[ \n]+|[ \n]+$/g, '');

// ——— Блоки ———
function table(node) {
  const t = node.tag === 'table' ? node : (function f(n) { for (const k of n.kids || []) { if (k.tag === 'table') return k; const r = f(k); if (r) return r; } })(node);
  if (!t) return null;
  const rowsOf = sec => (sec ? sec.kids.filter(k => k.tag === 'tr') : []);
  const thead = t.kids.find(k => k.tag === 'thead'), tbody = t.kids.find(k => k.tag === 'tbody');
  let headRows = rowsOf(thead), bodyRows = tbody ? rowsOf(tbody) : t.kids.filter(k => k.tag === 'tr');
  if (!headRows.length && bodyRows.length && bodyRows[0].kids.every(k => k.tag === 'th')) { headRows = [bodyRows[0]]; bodyRows = bodyRows.slice(1); }
  const cell = c => {
    let s = trimInline(inline(c.kids));
    if (has(c, 'ex') && s && !s.startsWith('{ex|')) s = '{ex|' + s + '}';
    const cs = +(c.attrs.colspan || 1), rs = +(c.attrs.rowspan || 1);
    return cs > 1 || rs > 1 ? { text: s, colspan: cs, rowspan: rs } : s;
  };
  const cellsOf = r => r.kids.filter(k => k.tag === 'td' || k.tag === 'th').map(cell);
  const headCells = headRows.length ? cellsOf(headRows[0]).map(c => (typeof c === 'string' ? c : c.text)) : [];
  const rows = headRows.slice(1).concat(bodyRows).map(cellsOf);
  if (!rows.length) return null;
  const b = { type: 'table', rows };
  if (headCells.length) b.head = headCells;
  const wide = cls(node).includes('wide') || cls(t).includes('wide');
  if (wide) b.keepTogether = false;
  return b;
}
function blocks(nodes, chapter) {
  const out = []; let loose = [];
  const flush = () => { const s = trimInline(inline(loose)); if (s) out.push({ type: 'paragraph', text: s }); loose = []; };
  for (const n of nodes) {
    if (n.tag === '#text') {
      const lab = n.text.match(/\{\{lab:(\w+)\}\}/g), tab = /\{\{table\}\}/.test(n.text);
      if (lab || tab) {
        flush();
        (lab || []).forEach(l => { const name = l.slice(6, -2); stats.labs[name] = (stats.labs[name] || 0) + 1; out.push({ type: 'interactive', name }); });
        if (tab && chapter.table) { const tb = table(parseHtml(chapter.table)); if (tb) out.push(tb); }
        const rest = n.text.replace(/\{\{[^}]+\}\}/g, '').trim(); if (rest) loose.push({ tag: '#text', text: rest });
      } else if (n.text.trim()) loose.push(n);
      continue;
    }
    if (['b', 'i', 'u', 'span', 'sup', 'br', 'a'].includes(n.tag)) { loose.push(n); continue; }
    flush();
    switch (n.tag) {
      case 'h4': case 'h3': case 'h2': { const s = trimInline(inline(n.kids)); if (s) out.push({ type: 'heading', level: n.tag === 'h2' ? 1 : 2, text: s }); break; }
      case 'p': { const s = trimInline(inline(n.kids)); if (s) out.push({ type: 'paragraph', text: s }); break; }
      case 'ul': case 'ol': {
        const items = n.kids.filter(k => k.tag === 'li').map(li => trimInline(inline(li.kids))).filter(Boolean);
        if (items.length) out.push({ type: 'list', ordered: n.tag === 'ol', items });
        break;
      }
      case 'table': { const b = table(n); if (b) out.push(b); break; }
      case 'div': {
        if (has(n, 'tblw')) { const b = table(n); if (b) out.push(b); break; }
        if (has(n, 'bins') || has(n, 'bkey') || has(n, 'bnorm') || has(n, 'btip') || has(n, 'bkhint')) {
          const kind = has(n, 'bkey') ? 'key' : has(n, 'bnorm') ? 'norm' : has(n, 'btip') ? 'tip' : 'note';
          const head = n.kids.find(k => k.tag === 'div' && has(k, 'h'));
          const inner = blocks(n.kids.filter(k => k !== head), chapter);
          if (inner.length) out.push({ type: 'callout', kind, ...(head ? { title: trimInline(inline(head.kids)) } : {}), blocks: inner.filter(b => b.type !== 'callout') });
          break;
        }
        out.push(...blocks(n.kids, chapter)); break;
      }
      case 'button': { const s = trimInline(inline([n])); if (s) out.push({ type: 'paragraph', text: s }); break; }
      default: stats.dropped[n.tag] = (stats.dropped[n.tag] || 0) + 1; out.push(...blocks(n.kids || [], chapter));
    }
  }
  flush();
  return out;
}

// ——— Главы ———
function loadChapter(id) {
  const dir = path.join(ROOT, 'src/chapters', id);
  const rd = f => { const p = path.join(dir, f); return fs.existsSync(p) ? fs.readFileSync(p, 'utf8') : ''; };
  const lessons = rd('lessons.js'), m = lessons.match(/^const\s+([A-Za-z_$][\w$]*)\s*=\s*\{/m);
  if (!m) return null;
  const box = { console, CHAPTERS: {}, LABS: {}, localStorage: { getItem() { return null }, setItem() {} }, document: { querySelector() { return null }, addEventListener() {} }, window: {} };
  vm.createContext(box);
  try {
    vm.runInContext(lessons + '\n;' + rd('bank.js') + '\n;' + rd('classic.js') + '\n;' + rd('index.js') + `\n;globalThis.__c=${m[1]};`, box, { filename: id });
  } catch (e) {
    // index.js мог ссылаться на то, чего в песочнице нет: достаточно того, что успело собраться.
    try { vm.runInContext(lessons + `\n;globalThis.__c=${m[1]};`, box); } catch (e2) { return null; }
  }
  return box.__c;
}

const splitNumbered = s => {
  const parts = s.split(/(?:^|\s)(?=\d{1,3}[.)]\s)/).map(x => x.trim()).filter(Boolean);
  const items = parts.map(x => x.replace(/^\d{1,3}[.)]\s*/, '').trim()).filter(Boolean);
  return /^\s*1[.)]\s/.test(s) && items.length >= 2 ? items : null;
};
const OPT_ID = i => String.fromCharCode(97 + (i % 26)) + (i >= 26 ? Math.floor(i / 26) : '');

const sel = new Set(only || Object.keys(course.LESSONS));
const chapters = [], report = { chapters: 0, lessons: 0, blocks: 0, exercises: 0, quizzes: 0, questions: 0, skippedBank: 0 };
const partsOut = [];
for (const part of course.PARTS) {
  const ids = [];
  for (const c of part.ch) {
    if (!sel.has(c.id) || !course.LESSONS[c.id]) continue;
    const ch = loadChapter(c.id); if (!ch) continue;
    const lessons = ch.lessons.map(l => {
      const sections = [];
      for (const [kind, key] of [['full', 'h'], ['lite', 'lite'], ['deep', 'deep'], ['easy', 'easy'], ['fix', 'fix']]) {
        if (!l[key] || !String(l[key]).trim()) continue;
        const b = blocks(parseHtml(String(l[key])).kids, ch);
        if (b.length) { sections.push({ kind, blocks: b }); report.blocks += b.length; }
      }
      report.lessons++;
      return { id: l.id, title: l.t, ...(l.hint ? { summary: esc(String(l.hint).replace(/\s+/g, ' ').trim()) } : {}), sections };
    }).filter(l => l.sections.length);
    const lessonOf = n => (ch.lessons[n - 1] ? ch.lessons[n - 1].id : null);
    const exercises = (ch.classic || []).map((e, i) => {
      const body = String(e.body || '').trim(), key = String(e.key || '').trim();
      const items = splitNumbered(body), ans = splitNumbered(key);
      const x = { id: 'e' + (e.n || i + 1), number: e.n || i + 1, stars: Math.min(5, Math.max(1, e.st || 1)), task: esc(String(e.task || '').trim()) };
      const l = lessonOf(e.l); if (l) x.lesson = l;
      if (e.obr) x.sample = esc(String(e.obr).trim());
      if (items) x.items = items.map(esc); else x.text = esc(body);
      if (items && ans && ans.length === items.length) x.answers = ans.map(esc); else if (key) x.key = esc(key);
      if (!x.items && !x.text) return null;
      return x;
    }).filter(Boolean);
    report.exercises += exercises.length;
    // Тренажёр: [слово с пропуском, ответ, почему, урок, варианты?, подпись?] → вопросы «один ответ».
    const byLesson = {};
    (ch.bank || []).forEach((b, i) => {
      const it = Array.isArray(b) ? { w: b[0], a: b[1], why: b[2], l: b[3], opts: b[4] } : b;
      const opts = it.opts && it.opts.length ? it.opts : ['н', 'нн'];
      if (!it.w || !opts.includes(it.a)) { report.skippedBank++; return; }
      // Больше восьми вариантов (выбор буквы из длинного ряда) в «один ответ» не помещается — это вопрос «ввод ответа».
      const q = opts.length > 8
        ? { id: 'b' + (i + 1), type: 'input', text: String(it.w) + '  [' + opts.join(' / ') + ']', explanation: String(it.why || ''), accepted: [String(it.a)] }
        : { id: 'b' + (i + 1), type: 'single', text: String(it.w), explanation: String(it.why || ''),
            options: opts.map((o, k) => ({ id: OPT_ID(k), text: String(o), ...(o === it.a ? { correct: true } : {}) })) };
      (byLesson[it.l || 0] = byLesson[it.l || 0] || []).push(q);
    });
    const quizzes = Object.keys(byLesson).filter(k => byLesson[k].length >= 2).map(k => ({
      id: 'q' + k, title: 'Тренажёр: ' + (+k ? 'урок ' + k : 'повторение'), ...(lessonOf(+k) ? { lesson: lessonOf(+k) } : {}), questions: byLesson[k].slice(0, 200),
    }));
    report.quizzes += quizzes.length; report.questions += quizzes.reduce((s, q) => s + q.questions.length, 0);
    chapters.push({ id: ch.id, title: ch.t, ...(ch.s ? { subtitle: esc(ch.s) } : {}), ...(ch.kicker ? { kicker: ch.kicker } : {}), ...(ch.src ? { source: ch.src } : {}), lessons, ...(exercises.length ? { exercises } : {}), ...(quizzes.length ? { quizzes } : {}) });
    ids.push(ch.id); report.chapters++;
  }
  if (ids.length) partsOut.push({ id: 'p' + part.n, title: part.t, chapters: ids });
}
const glossary = {};
for (const [id, g] of Object.entries(course.GLOSS || {})) glossary[id] = { title: g.t, text: esc(String(g.d || '')), ...(g.ex ? { example: esc(String(g.ex)) } : {}), ...(g.cat ? { category: g.cat } : {}) };
const book = {
  format: 'deixis-book', version: 1, id: opt('id') || 'interactive-russian', title: opt('title') || 'Интерактивный русский', subtitle: 'Учебник русского языка', language: 'ru',
  credits: 'Выгрузка из учебника «Интерактивный русский» (А. Ким). Источники глав указаны в каждой главе.', license: 'см. LICENSE-CONTENT.txt учебника',
  parts: partsOut, chapters, glossary,
};
fs.mkdirSync(path.dirname(OUT), { recursive: true });
fs.writeFileSync(OUT, JSON.stringify(book, null, 1));
console.log(JSON.stringify({ ...report, bytes: fs.statSync(OUT).size, labs: stats.labs && Object.keys(stats.labs).length, labsTotal: Object.values(stats.labs).reduce((a, b) => a + b, 0), dropped: stats.dropped }, null, 1));

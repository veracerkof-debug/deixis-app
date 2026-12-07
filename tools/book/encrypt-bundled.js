#!/usr/bin/env node
/*
 * Шифрование вшитой книги с ответами для Dev-APK (формат — core/.../BundledBook.kt).
 *
 *   DEIXIS_AUTHOR_KEY='<закрытый ключ автора, Base64>' node tools/book/encrypt-bundled.js <открытая-книга.deixis-book.json[.gz]> [--version c26432e+otvety] [--out android/phone/src/devAssets]
 *
 * Пишет textbook.deixis-book.enc и textbook.version. Ключ — тот же, что вставляется в Dev «Лицензии → Ключ автора».
 * Открытый файл в репозиторий не кладётся (путь android/phone/book-plain/ в .gitignore). Только встроенные модули Node.
 */
'use strict';
const fs = require('fs'), path = require('path'), zlib = require('zlib'), crypto = require('crypto');
const args = process.argv.slice(2);
const opt = n => { const i = args.indexOf('--' + n); return i >= 0 ? args[i + 1] : null; };
const pos = args.filter((a, i) => !a.startsWith('--') && !(i > 0 && args[i - 1].startsWith('--')));
const keyB64 = process.env.DEIXIS_AUTHOR_KEY;
if (pos.length < 1 || !keyB64) { console.error('Использование: DEIXIS_AUTHOR_KEY=… encrypt-bundled.js <книга.json|.gz> [--version V] [--out папка]'); process.exit(2); }
const src = path.resolve(pos[0]);
const outDir = path.resolve(opt('out') || path.join(__dirname, '../../android/phone/src/devAssets'));
const version = (opt('version') || (fs.existsSync(path.join(outDir, 'textbook.version')) ? fs.readFileSync(path.join(outDir, 'textbook.version'), 'utf8') : '')).trim();
if (!version) { console.error('Нужна --version (например c26432e+otvety)'); process.exit(2); }

let plain = fs.readFileSync(src);
if (!(plain[0] === 0x1f && plain[1] === 0x8b)) plain = zlib.gzipSync(plain, { level: 9 });

const ikm = Buffer.from(keyB64.replace(/\s+/g, ''), 'base64');
if (ikm.length < 32) { console.error('Ключ не похож на закрытый ключ автора'); process.exit(2); }
const key = Buffer.from(crypto.hkdfSync('sha256', ikm, Buffer.from('deixis-bundled-book-v1'), Buffer.from('aes-256-gcm'), 32));
const nonce = crypto.randomBytes(12);
const c = crypto.createCipheriv('aes-256-gcm', key, nonce);
c.setAAD(Buffer.from(version));
const ct = Buffer.concat([c.update(plain), c.final(), c.getAuthTag()]);
fs.mkdirSync(outDir, { recursive: true });
fs.writeFileSync(path.join(outDir, 'textbook.deixis-book.enc'), Buffer.concat([Buffer.from('DXBK1'), nonce, ct]));
fs.writeFileSync(path.join(outDir, 'textbook.version'), version + '\n');
console.log(`Записано: ${outDir}/textbook.deixis-book.enc (${ct.length} байт), версия ${version}`);

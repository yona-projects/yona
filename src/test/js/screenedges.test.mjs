// 화면 스크립트가 드문 입력(특수 문자가 든 이름, 빈 값, 보조 키)과 어긋난 순서(늦은 응답, 거듭 누르기, 요청 실패)를 바르게 다루는지 확인한다.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { pageWith, classicFromEsm, launch, FAKE_XHR, ROOT, JS } from './harness.mjs';
import { buildTs, openTs } from './tsmodule.mjs';

/** 인자까지 보이는 문구 함수, 알림 기록, 진행 막대 기록이다. */
const SETUP = { content: `window.__notes = []; window.__np = []; window.NProgress = { start() { __np.push('start'); }, done() { __np.push('done'); } };
  $yona.notify = $yona.alert = $yona.showAlert = (m) => window.__notes.push(m);` };
const real = ['lib/mustache.js', { content: 'window.Messages = function () { return [].slice.call(arguments).join("|"); };' }, 'lib/xss.js', 'common/yona.Common.js', SETUP];
const open = (html, scripts = []) => pageWith({ stubs: false, html, scripts: [...real, ...scripts] });
const notes = (page) => page.evaluate(() => window.__notes);
const wait = (page, ms = 40) => page.waitForTimeout(ms);
const finish = async (page) => { const errors = page.errors; await page.close(); assert.deepEqual(errors, []); };
/** 쓸 수 있는 localStorage이다. setContent 문서에서는 실제 저장소에 접근할 수 없다. */
const STORAGE = { content: `{ const m = new Map(); Object.defineProperty(window, 'localStorage', { configurable: true, value: { getItem: (k) => (m.has(k) ? m.get(k) : null), setItem: (k, v) => m.set(k, String(v)), removeItem: (k) => m.delete(k), key: (i) => [...m.keys()][i], get length() { return m.size; } } }); }` };

// ---- 파일 올리기 ----

const FILES = [{ content: FAKE_XHR }, 'esm/Files.js'];
async function paste(text) {
  const page = await open('<div id="up"><textarea id="t"></textarea><input type="file"></div>', FILES);
  const r = await page.evaluate((text) => {
    yona.Files.init({ sUploadURL: '/up' }); yona.Files.getUploader('#up', '#t', 'ns'); let table = null; yona.Files.attach({ pasteMarkdownTable: (d) => { table = d.markdownTableText; } }, 'ns');
    const data = new DataTransfer(); data.setData('text/plain', text); data.items.add(new File(['x'], 'image.png', { type: 'image/png' }));
    const e = new ClipboardEvent('paste', { clipboardData: data, bubbles: true, cancelable: true }); document.getElementById('t').dispatchEvent(e);
    return { table, prevented: e.defaultPrevented, sent: window.__xhrs.length };
  }, text);
  await finish(page); return r;
}

const ATTACH_HTML = '<form><div class="textarea-box"><textarea id="t">hello world</textarea></div><div class="attachment-files"><div class="attached-file attached-file-marker" data-mime="text/plain" data-name="a.txt" data-href="/files/5"><button type="button" class="btn-delete" data-id="5">x</button></div></div><input type="hidden" class="temporaryUploadFiles" value="5,6"><input type="file" name="filePath" class="file-upload__input" multiple></form>';
const openAttach = () => open(ATTACH_HTML, [{ content: 'window.__sent = []; yona.http = { post: (u) => new Promise((ok, bad) => __sent.push({ u, ok, bad })), ajax: (o) => new Promise((ok, bad) => __sent.push({ o, ok, bad })) };' }, 'esm/CommentAttachmentsUpdate.js']);

// ---- 코드 화면 ----

const TPL = `<script id="tplFileListItem" type="text/x-yona-template"><div class="row listitem" data-path="\${targetPath}"><div class="filename"><a href="\${path}" data-targetPath="\${targetPath}" data-type="\${type}">\${fileName}</a></div><div class="commitMsg">\${avatarImg}<span class="ml5"></span></div></div></script>`;
const folder = (name) => `<div class="row listitem" data-path="${name}"><a data-type="folder" data-targetpath="${name}" href="/b/x">${name}</a></div>`;
/** 폴더 목록 화면을 연다. 목록 요청은 `__sent`에 쌓이고 [listing]이 있으면 그 내용으로 답한다. */
async function openBrowser(folders, { listing = null, hash = '#', options = {} } = {}) {
  const page = await open(`<style>.x{}</style>${TPL}<div id="breadcrumbs"></div><select id="branches"></select><a id="new-file-link" href="/new?path=&branch=a%24%26b"></a><div class="code-viewer-wrap">${folders.map(folder).join('')}</div>`,
    [{ content: 'window.__sent = []; yona.http = { ajax: (u, o) => { __sent.push([u, o]); if (window.__listing) o.success({ data: JSON.parse(JSON.stringify(window.__listing)) }); } };' }, 'esm/service/code.Browser.js']);
  await page.evaluate(([listing, hash, options]) => { window.__listing = listing; history.replaceState(null, '', hash); new yona.code.Browser(Object.assign({ sProjectName: 'p', sMetaInfoURL: '/m', sBasePathURL: '/b', sInitialPath: '' }, options)); }, [listing, hash, options]);
  await wait(page); return page;
}
const requested = (page) => page.evaluate(() => window.__sent.map((s) => s[0]));

const thread = (id) => `<table><tr><td><div class="comment-thread-wrap" id="${id}" data-state="open"><div class="btn-thread-here btn-thread-minimize">b</div></div></td></tr></table>`;
const block = (file, inner = '') => `<div class="diff-partial-outer" data-f="${file}"><table class="diff-container" data-file-path="${file}"><tr><td>${file}</td></tr></table>${inner}</div>`;
const openDiff = (html, scripts = []) => open(`<div class="codediff-wrap"><div class="diffs-wrap"><div class="diff-body">${html}</div></div><div class="review-wrap"><a class="review-card" href="/x#thread-1">card</a></div></div>`,
  [{ content: '$.fn.effect = function () { return this; }; yona.Files = { getUploader() { return null; } }; yona.Attachments = function () {}; yona.CodeCommentThread = { init() {} };' }, 'esm/service/code.Diff.js', ...scripts]);

// ---- 이전 화면 ----

/** 이전 화면의 앱을 화면 없이 만든다. `fetch`는 `__routes`의 주소 앞부분에 맞는 응답을 준다. */
async function openMigration(routes) {
  const page = await open('<div id="migration-app" data-token="secret-token"></div>', ['lib/vue/vue.global.prod.js']);
  await page.clock.install();
  await page.evaluate((routes) => {
    window.__calls = []; window.__log = []; window.__unhandled = [];
    window.addEventListener('unhandledrejection', (e) => { window.__unhandled.push(String((e.reason && e.reason.message) || e.reason)); e.preventDefault(); });
    for (const k of ['log', 'error']) console[k] = (...a) => window.__log.push(a.map((x) => (x instanceof Error ? x.message : JSON.stringify(x))).join(' '));
    window.confirm = () => true; window.__routes = routes;
    window.fetch = async (url, init) => { const line = (init.method || 'GET') + ' ' + url; window.__calls.push(line); const key = Object.keys(window.__routes).find((k) => line.startsWith(k)); const r = key ? window.__routes[key] : { body: {} }; if (r.network) throw new TypeError('offline'); if (r.hold) await new Promise((x) => { window.__release = x; }); return new Response(JSON.stringify(r.body), { status: r.status || 200, headers: { 'Content-Type': 'application/json' } }); };
    const real = Vue.createApp; Vue.createApp = (o) => { o.template = '<div><div id="system-msg">{{ systemMessages.join("\\n") }}</div></div>'; const app = real(o); const mount = app.mount; app.mount = (s) => { window.__vm = mount(s); return window.__vm; }; return app; };
  }, routes);
  await page.addScriptTag({ content: classicFromEsm('esm/service/Migration.js') }); await page.clock.runFor(100); await wait(page);
  return page;
}
const GITHUB = { 'GET /migration/projects': { body: [] }, 'GET https://api.github.com/user/repos': { body: [] }, 'GET https://api.github.com/user': { body: { login: 'me' } } };
/** 원본과 대상을 골라 둔 상태로 만든다. */
const choose = (page, counts) => page.evaluate((counts) => { __vm.source = Object.assign({ owner: 'o', projectName: 'p', full_name: 'o/p', milestoneCount: 0, issueCount: 0, postCount: 0, assignees: [] }, counts); __vm.setDestination({ owner: { login: 'me', type: 'User' }, name: 'r' }); }, counts);
const step = async (page, ms) => { await page.clock.runFor(ms); await wait(page, 30); };

// ---- 셸 ----

const swapMain = `const old = document.querySelector('.shell-main'); const next = document.createElement('div'); next.className = 'shell-main'; next.innerHTML = '<p id="next" style="height:40px">새 본문</p>'; old.replaceWith(next); document.dispatchEvent(new CustomEvent('htmx:afterSettle'));`;

export const tests = [
  { name: '표 붙여넣기: 줄바꿈이 \\n인 표도 줄마다 나누고, 칸의 세로줄은 이스케이프한다', run: async () => {
    assert.deepEqual(await paste('a\tb\n1\t2\n'), { table: '| a | b |\n|---|---|\n| 1 | 2 |', prevented: true, sent: 0 });
    assert.equal((await paste('a|b\tc\r\n1\t2')).table, '| a\\|b | c |\n|------|---|\n| 1    | 2 |');
    assert.equal((await paste('줄\n바꿈\n둘\tc\r\n1\t2')).table, '| 줄 바꿈 둘 | c |\n|--------|---|\n| 1      | 2 |', '\\r\\n으로 나눈 표의 칸 안 줄바꿈은 공백이다');
  } },
  { name: '표 붙여넣기: 탭이 없는 글은 이미지와 함께 복사했어도 표로 바꾸지 않고 브라우저가 글로 붙이게 둔다', run: async () => {
    assert.deepEqual(await paste('보통 문장이다.\n둘째 줄이다.'), { table: null, prevented: false, sent: 0 });
  } },
  { name: '파일 처리기: 이름 공간 없이 올려도 한 번만 부르고, 하나라도 false이면 다른 처리기의 결과와 상관없이 올리지 않는다', run: async () => {
    const page = await open('', FILES);
    const r = await page.evaluate(() => { yona.Files.init({ sUploadURL: '/up' }); let calls = 0; const no = () => { calls++; return false; }; yona.Files.attach('beforeUpload', no); yona.Files.uploadFile(new File(['x'], 'a')); const once = [calls, __xhrs.length];
      yona.Files.attach('beforeUpload', () => undefined, 'ns'); yona.Files.uploadFile(new File(['x'], 'a'), 'ns'); return { once, namespaced: __xhrs.length }; });
    await finish(page); assert.deepEqual(r, { once: [1, 0], namespaced: 0 });
  } },
  { name: '댓글 첨부: 글자를 끌어 놓으면 브라우저가 옮기게 두고, 고른 파일이 없으면 진행 막대를 시작하지 않는다', run: async () => {
    const page = await openAttach();
    const r = await page.evaluate(() => { const fire = (type) => { const dataTransfer = new DataTransfer(); dataTransfer.setData('text/plain', 'hello'); const e = new DragEvent(type, { dataTransfer, bubbles: true, cancelable: true }); document.getElementById('t').dispatchEvent(e); return e.defaultPrevented; }; const prevented = ['dragenter', 'dragover', 'drop'].map(fire); $('.file-upload__input').trigger('change'); return { prevented, np: __np, border: document.getElementById('t').style.border }; });
    await finish(page); assert.deepEqual(r, { prevented: [false, false, false], np: [], border: '' });
  } },
  { name: '댓글 첨부: 실제로 글자를 골라 끌면 다른 자리로 옮겨진다', run: async () => {
    const page = await openAttach();
    await page.evaluate(() => { const t = document.getElementById('t'); t.style.cssText = 'font:20px monospace;width:400px;height:60px;padding:0;border:0'; t.focus(); t.setSelectionRange(0, 6); });
    const b = await page.locator('#t').boundingBox(); const w = await page.evaluate(() => { const s = document.createElement('span'); s.style.font = '20px monospace'; s.textContent = 'x'; document.body.append(s); const r = s.getBoundingClientRect().width; s.remove(); return r; });
    await page.mouse.move(b.x + w * 2, b.y + 12); await page.mouse.down(); await page.mouse.move(b.x + w * 6, b.y + 12, { steps: 4 }); await page.mouse.move(b.x + w * 11.4, b.y + 12, { steps: 8 }); await page.mouse.up(); await wait(page, 80);
    const value = await page.inputValue('#t'); await finish(page); assert.equal(value, 'worldhello ');
  } },
  { name: '댓글 첨부: 올린 파일은 입력에 남지 않아 폼과 함께 다시 보내지 않는다', run: async () => {
    const page = await openAttach(); await page.setInputFiles('.file-upload__input', [{ name: 'a.txt', mimeType: 'text/plain', buffer: Buffer.from('x') }, { name: 'b.txt', mimeType: 'text/plain', buffer: Buffer.from('y') }]);
    const r = await page.evaluate(async () => { const names = __sent.map((s) => s.o.data.get('filePath').name); __sent.forEach((s, i) => s.ok({ id: i + 7, name: names[i], url: '/files/' + i, mimeType: 'text/plain', size: 1 })); await new Promise((x) => setTimeout(x, 30)); return { names, left: document.querySelector('.file-upload__input').files.length, np: __np, ids: $('.temporaryUploadFiles').val() }; });
    await finish(page); assert.deepEqual(r, { names: ['a.txt', 'b.txt'], left: 0, np: ['start', 'done'], ids: '5,6,7,8' });
  } },
  { name: '댓글 첨부: 지우기에 실패하면 본문 링크와 목록을 남기고 알린다. 성공하면 그때 지운다', run: async () => {
    const page = await openAttach();
    const state = () => page.evaluate(() => [$('#t').val(), $('.temporaryUploadFiles').val(), $('.attached-file').length]);
    await page.evaluate(() => { $('#t').val('앞 [a.txt](/files/5) 뒤'); $('.btn-delete').trigger('click').trigger('click'); }); const before = await state();
    await page.evaluate(() => __sent[0].bad({ status: 403, statusText: 'Forbidden' })); await wait(page); const failed = await state();
    await page.evaluate(() => { $('.btn-delete')[0].click(); }); await page.evaluate(() => __sent[1].ok('')); await wait(page); const done = await state();
    const n = await notes(page); await finish(page);
    assert.deepEqual(before, ['앞 [a.txt](/files/5) 뒤', '5,6', 1]); assert.deepEqual(failed, before); assert.deepEqual(n, ['common.attach.error.delete|403|Forbidden']); assert.deepEqual(done, ['앞  뒤', '6', 0]);
  } },
  { name: '댓글 쓰기: 등록을 누른 직후 Esc를 누르면 등록하지 않고 초안도 남는다. 다시 누르면 한 번 등록한다', run: async () => {
    const page = await open('<form id="comment-form"><textarea></textarea></form>', [{ content: 'window.__draft = "있음"; window.temporarySaveHandler = () => {}; window.cancelAllDraftTimers = () => {}; window.removeCurrentPageTemprarySavedContent = () => { window.__draft = "없음"; }; window.__submits = 0; HTMLFormElement.prototype.submit = () => { window.__submits++; };' }, 'esm/CommentForm.js']);
    await page.fill('textarea', '댓글'); await page.evaluate(() => { $('#comment-form').trigger('submit'); }); await page.keyboard.press('Escape'); await wait(page, 450);
    const cancelled = await page.evaluate(() => [__submits, __draft]); await page.evaluate(() => { $('#comment-form').trigger('submit'); }); await wait(page, 450); const sent = await page.evaluate(() => [__submits, __draft]);
    await finish(page); assert.deepEqual([cancelled, sent], [[0, '있음'], [1, '없음']]);
  } },
  { name: '사용자 메뉴: 덮는 패널이 없는 화면은 본문을 누르거나 F를 눌러도 열림 상태를 바꾸지 않는다', run: async () => {
    const page = await open('<div id="main"><p>본문</p></div><nav class="gnb-usermenu-dropdown"></nav>', [STORAGE, { content: 'window.UsermenuUrl = "/um"; window.UsermenuGetFoveriteProjectsUrl = "/fl"; yona.http = { get: (u) => Promise.resolve(u === "/fl" ? { projectIds: [] } : "") }; localStorage.setItem("shallWeOpenLeftNavigation", "true");' }, 'esm/Usermenu.js']);
    await wait(page); const r = await page.evaluate(() => { const read = () => localStorage.getItem('shallWeOpenLeftNavigation'); $('#main p').trigger('click'); const clicked = read(); localStorage.setItem('shallWeOpenLeftNavigation', 'false'); document.dispatchEvent(new KeyboardEvent('keypress', { key: 'f', bubbles: true })); return [clicked, read()]; });
    await finish(page); assert.deepEqual(r, ['true', 'false']);
  } },
  { name: '사용자 메뉴: 검색어를 전체 선택해 Delete로 지워도 목록이 모두 돌아온다', run: async () => {
    const page = await open('<input class="search-input"><ul><li class="user-li">Alpha</li><li class="org-li">Beta</li></ul>', [STORAGE, 'esm/Usermenu.js']); await wait(page);
    const shown = () => page.evaluate(() => [...document.querySelectorAll('li')].map((e) => e.style.display !== 'none')); await page.focus('.search-input'); await page.keyboard.type('alp'); const filtered = await shown(); await page.keyboard.press('Control+a'); await page.keyboard.press('Delete'); const cleared = await shown();
    await finish(page); assert.deepEqual([filtered, cleared], [[true, false], [true, true]]);
  } },
  { name: '차이 화면: 선택자로 읽을 수 없는 해시여도 오류 없이 접힌 스레드 단추의 자리를 정한다', run: async () => {
    const page = await openDiff(thread('t1')); await page.evaluate(() => { history.replaceState(null, '', '#a/b%'); new yona.code.Diff({}); }).catch((e) => page.errors.push(e.message.split('\n')[0]));
    const right = await page.evaluate(() => document.querySelector('.btn-thread-here').style.right); await finish(page); assert.notEqual(right, '');
  } },
  { name: '차이 화면: 트리에서 파일 하나만 보는 중에 다른 파일의 리뷰 카드를 누르면 모두 보이게 되돌리고 그 스레드로 간다', run: async () => {
    const page = await openDiff(block('a.txt') + '<div style="height:3000px"></div>' + block('b.txt', thread('thread-1')), ['esm/service/code.DiffTree.js']);
    await page.evaluate(() => { new yona.code.Diff({}); new yona.code.DiffTree({}); $('.diff-tree li.file a').first()[0].click(); }); const hidden = await page.evaluate(() => $('[data-f="b.txt"]').css('display'));
    await page.evaluate(() => { document.querySelector('a.review-card').click(); }); await wait(page, 100);
    const r = await page.evaluate(() => ({ shown: $('[data-f="b.txt"]').css('display'), top: Math.round(document.getElementById('thread-1').getBoundingClientRect().top), max: Math.round(document.documentElement.scrollHeight - innerHeight - scrollY), all: $('.diff-tree-all').hasClass('active') }));
    await finish(page); assert.equal(hidden, 'none'); assert.equal(r.shown, 'block'); assert.equal(r.all, true); assert.ok(r.top === 50 || r.max <= 1, JSON.stringify(r));
  } },
  { name: '변경 파일 트리: constructor나 __proto__ 폴더가 있어도 만들어지고, 폴더 이름은 Tab과 Enter로 고를 수 있다', run: async () => {
    const page = await openDiff(block('constructor/a.txt') + block('__proto__/toString/b.txt'), ['esm/service/code.DiffTree.js']); await page.evaluate(() => { new yona.code.DiffTree({}); });
    const names = await page.evaluate(() => $('li.folder > .name').map((i, e) => e.textContent).get()); await page.focus('.diff-tree-all'); await page.keyboard.press('Tab'); const focused = await page.evaluate(() => document.activeElement.textContent); await page.keyboard.press('Enter');
    const shown = await page.evaluate(() => $('.diff-partial-outer').map((i, e) => e.style.display !== 'none').get()); await finish(page); assert.deepEqual(names, ['constructor', '__proto__', 'toString']); assert.equal(focused, 'constructor'); assert.deepEqual(shown, [true, false]);
  } },
  { name: '코드 목록: 한글, 공백, 퍼센트, #이 든 폴더를 펼치고 다시 누르면 접는다. 요청 주소는 조각마다 인코딩한다', run: async () => {
    for (const [name, url] of [['한글 폴더', '/m/%ED%95%9C%EA%B8%80%20%ED%8F%B4%EB%8D%94'], ['100%', '/m/100%25'], ['a%20b', '/m/a%2520b'], ['a#b?', '/m/a%23b%3F'], ['2026', '/m/2026']]) {
      const page = await openBrowser([name], { listing: { 'x.txt': { type: 'file' } } }); const click = async () => { await page.click('.listitem > a[data-type=folder]'); await wait(page, 60); };
      await click(); const opened = await page.evaluate(() => $('.list-wrap').map((i, e) => e.style.display).get()); await click(); const closed = await page.evaluate(() => $('.list-wrap').map((i, e) => e.style.display).get());
      const urls = await requested(page); const crumbs = await page.evaluate(() => $('#breadcrumbs a').map((i, e) => e.textContent).get()); await finish(page);
      assert.deepEqual([opened, closed, urls, crumbs], [['block'], ['none'], [url], ['p', name]], name);
    }
  } },
  { name: '코드 목록: 나중에 그린 목록의 주소도 경로 조각마다 인코딩하고, 폴더의 앵커는 온전한 경로이다', run: async () => {
    const page = await openBrowser(['src'], { listing: { 'a#b?.txt': { type: 'file' }, main: { type: 'folder' }, '50%': { type: 'folder' } } }); await page.click('.listitem > a[data-type=folder]'); await wait(page, 60);
    const hrefs = await page.evaluate(() => Object.fromEntries($('.list-wrap .filename a').map((i, e) => [[e.textContent, e.getAttribute('href')]]).get())); await finish(page);
    assert.deepEqual(hrefs, { main: '/b/src/main#cb-src/main', '50%': '/b/src/50%25#cb-src/50%25', 'a#b?.txt': '/b/src/a%23b%3F.txt' });
  } },
  { name: '코드 목록: 계정이 없는 작성자의 그림에는 주소를 달지 않는다', run: async () => {
    const page = await openBrowser(['src'], { listing: { a: { type: 'file', avatar: '/x.png' }, b: { type: 'file', avatar: '/x.png', userLoginId: 'kim' } } }); await page.click('.listitem > a[data-type=folder]'); await wait(page, 60);
    const r = await page.evaluate(() => $('.commitMsg > .avatar-wrap').map((i, e) => [[e.getAttribute('href'), e.querySelector('img').getAttribute('src')]]).get()); await finish(page); assert.deepEqual(r, [[null, '/x.png'], ['/kim', '/x.png']]);
  } },
  { name: '코드 목록: 새 파일 링크의 경로를 인코딩하고 다른 질의 값은 바꾸지 않는다', run: async () => {
    const page = await openBrowser(['a&b', 'c$1'], { listing: { x: { type: 'file' } } }); const href = () => page.evaluate(() => $('#new-file-link').attr('href'));
    await page.click('.listitem > a >> nth=0'); await wait(page, 60); const first = await href(); await page.click('[data-path="c$1"] > a'); await wait(page, 60); const second = await href(); await finish(page);
    assert.deepEqual([first, second], ['/new?path=a%26b/&branch=a%24%26b', '/new?path=c%241/&branch=a%24%26b']);
  } },
  { name: '코드 목록: Ctrl, Command, Shift를 누른 클릭은 펼치지 않고 브라우저에 맡긴다', run: async () => {
    const page = await openBrowser(['src']); const r = await page.evaluate(() => [{ ctrlKey: true }, { metaKey: true }, { shiftKey: true }].map((init) => { let prevented = true; document.addEventListener('click', (e) => { prevented = e.defaultPrevented; e.preventDefault(); }, { once: true }); document.querySelector('.listitem > a').dispatchEvent(new MouseEvent('click', Object.assign({ bubbles: true, cancelable: true }, init))); return prevented; })); await wait(page); const n = (await requested(page)).length; await finish(page); assert.deepEqual([r, n], [[false, false, false], 0]);
  } },
  { name: '코드 목록: 하위 목록을 읽지 못하면 이유를 알리고 진행 막대를 끝낸다', run: async () => {
    const page = await openBrowser(['src']); await page.click('.listitem > a'); await wait(page, 60); await page.evaluate(() => { __sent[0][1].error({ status: 403, statusText: 'Forbidden' }); }); const r = [await notes(page), await page.evaluate(() => __np)]; await finish(page); assert.deepEqual(r, [['error.forbidden'], ['start', 'done']]);
  } },
  { name: '코드 목록: 프로젝트 이름과 폴더 이름은 경로 표시에서 글자로만 보인다', run: async () => {
    const page = await openBrowser(['<b>x</b>'.replace(/</g, '&lt;')], { options: { sProjectName: 'p' } }); await page.click('.listitem > a'); await wait(page, 60); const r = await page.evaluate(() => [$('#breadcrumbs b').length, $('#breadcrumbs').text()]); await finish(page); assert.equal(r[0], 0); assert.match(r[1], /<b>x<$|b>/);
  } },
  { name: '풀 리퀘스트 쓰기: 늦게 온 앞 요청의 결과는 버리고, 한쪽 브랜치가 비면 검사하지 않는다', run: async () => {
    const page = await openWrite(); const result = (n) => `<div id="mergeResult" data-conflict="false" data-commits="${n}" data-pullrequest-title="t${n}" data-pullrequest-body="b${n}"></div>`;
    await page.evaluate(() => { $('#fb').val('second').trigger('change'); }); const r = await page.evaluate(async ([one, two]) => { __sent[1].ok(two); await new Promise((x) => setTimeout(x, 10)); const np = __np.slice(); __sent[0].ok(one); await new Promise((x) => setTimeout(x, 10)); const seen = [$('#numOfCommits').text(), $('#title').val()]; $('#tb').val('').trigger('change'); return { np, seen, sent: __sent.length }; }, [result(1), result(2)]);
    await finish(page); assert.deepEqual(r, { np: ['start', 'start', 'done'], seen: ['2', 't2'], sent: 2 });
  } },
  { name: '풀 리퀘스트 쓰기: 되살린 초안은 병합 검사의 결과나 실패로 덮어쓰지 않는다', run: async () => {
    for (const fail of [false, true]) {
      const page = await openWrite('쓰던 본문'); const r = await page.evaluate(async (fail) => { if (fail) __sent[0].bad({ status: 500, statusText: 'x' }); else __sent[0].ok('<div id="mergeResult" data-conflict="false" data-commits="1" data-pullrequest-title="제목" data-pullrequest-body="커밋"></div>'); await new Promise((x) => setTimeout(x, 10)); return [$('textarea').val(), $('#title').val()]; }, fail);
      await finish(page); assert.deepEqual(r, ['쓰던 본문', fail ? '' : '제목']);
    }
  } },
  { name: '라벨 편집: 이름과 분류에 따옴표가 있어도 추가 요청을 보내고, 이미 있는 이름은 알아본다', run: async () => {
    const page = await openLabels(); await page.evaluate(async () => { const add = (n) => { $('#f [name=category]').val('분"류'); $('#f [name=name]').val(n); $('#f').trigger('submit'); }; add('새"이름'); __sent[0].bad({ status: 500, statusText: 'x' }); await new Promise((x) => setTimeout(x, 20)); __notes.length = 0; add('있"음'); }); await wait(page);
    const r = [await page.evaluate(() => __sent.map((s) => s.o.data.labelName)), await notes(page)]; await finish(page); assert.deepEqual(r, [['새"이름'], ['label.error.duplicated']]);
  } },
  { name: '라벨 편집: 라벨과 분류의 수정이 실패하면 고치던 창을 닫지 않는다', run: async () => {
    for (const [button, form] of [['.upd', 'elab'], ['.cat', 'ecat']]) {
      const page = await openLabels(); const modal = await page.evaluate(async ([button, form]) => { $(button).trigger('click'); $(`#${form} .btnSubmit`).trigger('click'); __sent[0].bad({ status: 400, statusText: 'Bad', responseText: '' }); await new Promise((x) => setTimeout(x, 20)); return __modal; }, [button, form]);
      const n = await notes(page); await finish(page); assert.deepEqual(modal, ['show ' + form]); assert.equal(n.length, 1);
    }
  } },
  { name: '마일스톤 보기: 열고 닫기에 실패하면 상태가 든 안내 하나만 뜬다', run: async () => {
    const page = await open('<div class="attachments"></div><button data-request-method="put" data-request-uri="/close">닫기</button>', [{ content: 'yona.Attachments = function () {}; window.fetch = () => Promise.resolve(new Response("", { status: 404 }));' }, 'esm/Request.js', 'esm/service/milestone.View.js']); await page.evaluate(() => { new yona.milestone.View({}); }); await page.click('button'); await wait(page);
    const n = await notes(page); await finish(page); assert.deepEqual(n, ['error.failedTo|닫기|404|']);
  } },
  { name: '조직 가입 신청: 실패하면 번역된 문구로 알린다', run: async () => {
    const page = await open('<a id="enrollBtn" href="/e">e</a>', [{ content: 'yona.http = { ajax: (u, o) => o.error({ status: 500 }) };' }, 'esm/service/organization.Global.js']); await page.evaluate(() => { new yona.organization.Global(); $('#enrollBtn').trigger('click'); }); const n = await notes(page); await finish(page); assert.deepEqual(n, ['error.internalServerError']);
  } },
  { name: '구성원 후보: 늦게 온 앞 검색어의 응답이 목록과 고른 사람을 바꾸지 않는다(프로젝트, 조직, 공통 자동 완성)', run: async () => {
    for (const [file, name] of [['esm/service/project.Member.js', 'project.Member'], ['esm/service/organization.Member.js', 'organization.Member'], ['esm/ui/Typeahead.js', null]]) {
      const page = await open('<div class="members"></div><input id="loginId">', [{ content: 'window.__sent = []; $yona.sendForm = (o) => __sent.push(o);' }, 'esm/ui/Typeahead.js', ...(name ? [file] : [])]);
      const r = await page.evaluate(async (name) => { if (name) new (name.split('.').reduce((o, k) => o[k], yona))({ sActionURL: '/u' }); else new yona.ui.Typeahead('#loginId', { sActionURL: '/u' }); const i = document.getElementById('loginId'); i.focus(); __sent.length = 0; const xhr = { getResponseHeader: () => 'items 1/9' }; const make = (l) => (name ? { info: l, loginId: l + '-id' } : l);
        const type = (v) => { i.value = v; i.dispatchEvent(new KeyboardEvent('keyup', { key: 'x', bubbles: true })); }; type('a'); type('ab'); __sent[1].fOnLoad([make('abc')], 'ok', xhr); __sent[0].fOnLoad([make('old-abx')], 'ok', xhr); const shown = [...document.querySelectorAll('.typeahead li')].map((e) => e.dataset.value); i.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true })); i.dispatchEvent(new KeyboardEvent('keyup', { key: 'Enter', bubbles: true })); return [shown, i.value]; }, name);
      await finish(page); assert.deepEqual(r, [['abc'], name ? 'abc-id' : 'abc'], file);
    }
  } },
  { name: '자동 완성: 입력란을 떠난 뒤에 온 응답은 목록을 열지 않는다', run: async () => {
    const page = await open('<input id="i"><input id="other">', [{ content: 'window.__sent = []; $yona.sendForm = (o) => __sent.push(o);' }, 'esm/ui/Typeahead.js']);
    const r = await page.evaluate(() => { new yona.ui.Typeahead('#i', { sActionURL: '/u', htData: { minLength: 1 } }); const i = document.getElementById('i'); i.focus(); i.value = 'a'; i.dispatchEvent(new KeyboardEvent('keyup', { key: 'a', bubbles: true })); document.getElementById('other').focus(); __sent[0].fOnLoad(['abc'], 'ok', { getResponseHeader: () => null }); const m = document.querySelector('.typeahead'); return !!m && m.style.display === 'block'; }); await finish(page); assert.equal(r, false);
  } },
  { name: '구성원 추가: 응답이 JSON이 아니면 상태에 맞는 문구로 알린다', run: async () => {
    for (const [status, text, expected] of [[403, '<html></html>', 'error.forbidden'], [500, '', 'error.internalServerError'], [0, '', 'error.internalServerError'], [400, '{"loginId":["없는 사용자"]}', '없는 사용자'], [400, '{}', 'error.internalServerError']]) {
      const page = await openMembers(); await page.evaluate(([status, responseText]) => { window.__fail = { status, responseText }; $('#addNewMember').trigger('submit'); }, [status, text]); await wait(page); const n = await notes(page); await finish(page); assert.deepEqual(n, [expected]);
    }
  } },
  { name: '구성원 역할: 바꾸지 못하면 알리고 마지막으로 저장된 역할로 되돌린다', run: async () => {
    const page = await openMembers(); const role = () => page.evaluate(() => [$('.d-label').text(), $('input[name="roleof-kim"]').val(), $('li.active').attr('data-value')]);
    await page.evaluate(() => { $('li[data-value=2] a').trigger('click'); __sent[0].fOnError({ status: 403, statusText: 'x' }); }); await wait(page); const reverted = await role();
    await page.evaluate(() => { $('li[data-value=2] a').trigger('click'); __sent[1].fOnLoad('', 'success', { responseText: '' }); }); await wait(page); await page.evaluate(() => { $('li[data-value=3] a').trigger('click'); __sent[2].fOnError({ status: 500, statusText: 'x' }); }); await wait(page); const kept = await role(); const n = await notes(page); await finish(page);
    assert.deepEqual([reverted, kept, n], [['관리자', '1', '1'], ['구성원', '2', '2'], ['error.forbidden', 'error.internalServerError']]);
  } },
  { name: '구성원 역할: 역할 메뉴를 열려고 단추의 라벨을 누르는 것은 역할 변경 요청이 아니다', run: async () => {
    const page = await openMembers(); const r = await page.evaluate(() => { $('.d-label').children().addBack().last().trigger('click'); const opened = __sent.length; $('li[data-value=2] a').trigger('click'); $('.d-label').children().addBack().last().trigger('click'); const picked = __sent.length; __sent[0].fOnError({ status: 403 }); $('.d-label').children().addBack().last().trigger('click'); return [opened, picked, __sent.length]; }); await finish(page); assert.deepEqual(r, [0, 1, 1]);
  } },
  { name: '프로젝트 설정: 이름의 예약어 검사가 새 프로젝트와 같다(대소문자 무시, .wiki로 끝나는 이름)', run: async () => {
    const page = await openSetting(); const r = await page.evaluate(() => ['.GIT', 'foo.wiki', 'foo.WIKI', 'wiki', 'foo'].map((v) => { $('#project-name').val(v); return $('#save').triggerHandler('click'); })); const n = await notes(page); await finish(page);
    assert.deepEqual(r, [false, false, false, true, true]); assert.deepEqual(n, Array(3).fill('project.name.reserved.alert'));
  } },
  { name: '프로젝트 설정: 코드를 끈 뒤 풀 리퀘스트나 리뷰를 켜면 기본 브랜치와 저장소 종류 설정도 다시 보인다', run: async () => {
    for (const id of ['menuSettingPullRequest', 'menuSettingReview']) { const page = await openSetting(); await page.click('#menuSettingCode'); await page.click('#' + id); const r = await page.evaluate(() => ['menuSettingCode'].map((i) => document.getElementById(i).checked).concat(['defaultBranceSettingPanel', 'subMenuProjectChangeVCS'].map((i) => $('#' + i).css('display')))); await finish(page); assert.deepEqual(r, [true, 'block', 'block'], id); }
  } },
  { name: '되돌릴 수 없는 요청: "예"를 거듭 눌러도 한 번만 보내고, 실패하면 다시 보낼 수 있다(저장소 종류, 프로젝트 삭제, 조직 삭제)', run: async () => {
    for (const [file, name, button, input, modal, key] of [['project.ChangeVCS', 'project.ChangeVCS', 'btnChangeVCSExec', 'vcsConfirmName', 'alertChangeVCS', 'sProjectName'], ['project.Delete', 'project.Delete', 'btnDeleteExec', 'deleteConfirmName', 'alertDeletion', 'sProjectName'], ['organization.Delete', 'organization.Delete', 'btnDeleteExec', 'deleteConfirmName', 'alertDeletion', 'sOrgName']]) {
      const page = await open(`<div id="${modal}"><input id="${input}"><button id="${button}">예</button></div>`, [{ content: `window.__sent = []; window.bootstrap = { Modal: { getOrCreateInstance: () => ({ hide() {} }) } }; yona.http = { ajax: (u, o) => __sent.push(() => (o || u).error({ responseText: "" })) }; yona.Request = { send: () => new Promise((ok) => __sent.push(() => ok({ ok: false }))) };` }, `esm/service/${file}.js`]);
      const r = await page.evaluate(async ([name, button, input, key]) => { new (name.split('.').reduce((o, k) => o[k], yona))({ [key]: 'o' }); const b = $('#' + button); $('#' + input).val('o').trigger('input'); b.trigger('click').trigger('click'); const first = [__sent.length, b.prop('disabled')]; $('#' + input).trigger('input'); b.trigger('click'); const typed = __sent.length; __sent[0](); await new Promise((x) => setTimeout(x, 10)); $('#' + input).trigger('input'); b.trigger('click'); return { first, typed, again: __sent.length }; }, [name, button, input, key]);
      await finish(page); assert.deepEqual(r, { first: [1, true], typed: 1, again: 2 }, file);
    }
  } },
  { name: '비밀번호 재설정: 바르게 고치면 앞서 띄운 오류 말풍선이 닫힌다', run: async () => {
    const page = await open('<form name="passwordReset"><input id="password" name="password"><input id="retypedPassword" name="retypedPassword"></form>', [{ content: 'window.__shown = new Set(); $yona.showPopover = (el) => el.each((i, e) => __shown.add(e.name)); $yona.hidePopover = (el) => el.each((i, e) => __shown.delete(e.name));' }, 'esm/ui/FormValidator.js', 'esm/service/resetPassword.js']);
    const r = await page.evaluate(() => { new yona.resetPassword(); const set = (a, b) => { $('#password').val(a); $('#retypedPassword').val(b); $('#password').trigger('focusout'); return [...__shown]; }; return [set('short', 'short'), set('long-enough', 'long-enough')]; }); await finish(page); assert.deepEqual(r, [['password'], []]);
  } },
  { name: '프로필 이미지: 올리는 동안 진행 막대가 비율만큼 차고, 자른 이미지를 올린 결과는 자르기 창을 다시 열지 않으며 실패는 한 번만 알린다', run: async () => {
    const page = await open('<form id="frmAvatar" class="avatar-frm"><span class="avatar-wrap"><img></span><div class="upload-progress" style="display:none"><div class="bar"></div></div><input type="file"></form><div id="avatarCropWrap"><div class="modal-body"><img></div></div>', [{ content: FAKE_XHR }, { content: 'window.__modal = 0; window.bootstrap = { Modal: { getOrCreateInstance: () => ({ show() { __modal++; } }) } }; yona.ui = { FormValidator: function () { this.setMessage = () => {}; } }; $yona.showTab = () => {}; window.__submits = 0;' }, 'esm/Files.js', 'esm/service/user.Setting.js']);
    const r = await page.evaluate(() => { yona.Files.init({ sUploadURL: '/up' }); $('#frmAvatar').on('submit', (e) => { e.preventDefault(); __submits++; }); new yona.user.Setting({}); const file = (n) => new File(['x'], n, { type: 'image/png' }); const ns = $('.avatar-frm').attr('data-namespace'); yona.Files.uploadFile(file('a.png'), ns);
      __xhrs[0].progress(40, 100); const bar = [$('.upload-progress').css('display'), $('.bar')[0].style.width]; const ok = JSON.stringify({ id: 1, name: 'a', url: '/f/1', mimeType: 'image/png' }); __xhrs[0].finish(200, 'OK', 'application/json', ok); const first = __modal;
      yona.Files.uploadFile(file('c.png'), 'avatarCropUpload'); __xhrs[1].finish(200, 'OK', 'application/json', ok); const cropped = [__modal, __submits]; yona.Files.uploadFile(file('c.png'), 'avatarCropUpload'); __xhrs[2].finish(500, 'Err', 'text/plain', ''); return { bar, first, cropped, alerts: __notes.length }; });
    await finish(page); assert.deepEqual(r, { bar: ['block', '40%'], first: 1, cropped: [1, 1], alerts: 1 });
  } },
  { name: '2단 보기: Ctrl, Command, Shift를 누른 클릭은 브라우저에 맡기고, 저장소를 쓸 수 없어도 초기화가 끝난다', run: async () => {
    const page = await open('<input type="checkbox" id="two-column-mode"><ul><li class="post-item"><a class="title" href="#issue">이슈</a></li></ul>', [STORAGE, { content: 'window.bootstrap = { Offcanvas: function () { this.show = () => {}; this.hide = () => {}; }, Popover: function () {} };' }, 'esm/service/twoColumnMode.js']);
    const r = await page.evaluate(() => { localStorage.setItem('useTwoColumnMode', 'true'); _initTwoColumnMode(); const click = (init) => { const e = new MouseEvent('click', Object.assign({ bubbles: true, cancelable: true }, init)); let prevented; document.addEventListener('click', (x) => { prevented = x.defaultPrevented; x.preventDefault(); }, { once: true }); document.querySelector('.title').dispatchEvent(e); return prevented; }; const modified = [{ ctrlKey: true }, { metaKey: true }, { shiftKey: true }].map((i) => click(i)); const panel = $('#pageslide').length, mark = $('.highlightBg').length;
      Object.defineProperty(window, 'localStorage', { get() { throw new DOMException('denied', 'SecurityError'); } }); $('#two-column-mode').off('click'); let error = null; try { _initTwoColumnMode(); $('#two-column-mode').trigger('click'); } catch (e) { error = e.name; } return { modified, panel, mark, error }; });
    await finish(page); assert.deepEqual(r, { modified: [false, false, false], panel: 0, mark: 0, error: null });
  } },
  { name: '데이터 가져오기: tus를 쓸 수 없어 한 번에 올릴 때도 교체 확인을 먼저 묻는다', run: async () => {
    const page = await open('<form id="importForm"><input id="file" type="file"><button type="submit">go</button></form>', ['esm/service/site.DataImport.js']); await page.evaluate(() => { window.__asked = []; window.__answer = false; window.confirm = (m) => { __asked.push(m); return __answer; }; window.__submits = 0; HTMLFormElement.prototype.submit = () => { __submits++; }; new yona.site.DataImport({ sConfirm: '교체' }); });
    await page.setInputFiles('#file', { name: 'a.json', mimeType: 'application/json', buffer: Buffer.from('{}') }); await page.click('button'); const no = await page.evaluate(() => [__asked.length, __submits]); await page.evaluate(() => { __answer = true; }); await page.click('button'); const yes = await page.evaluate(() => [__asked.length, __submits]); await finish(page); assert.deepEqual([no, yes], [[1, 0], [2, 1]]);
  } },
  { name: '이전: 이슈가 20건을 넘어도 모두 보낼 때까지 단추가 꺼져 있고, 실패한 것도 끝난 것으로 세어 바로 풀린다', run: async () => {
    const issues = Array.from({ length: 30 }, (_, i) => ({ issue: { id: i, title: 't' + i, body: 'b' } })); const page = await openMigration({ ...GITHUB, 'GET /migration/o/projects/p/labels': { body: { labels: {} } }, 'GET /migration/o/projects/p/issuelabel': { body: { issueLabelPairs: [] } }, 'GET /migration/o/projects/p/issues': { body: { issues } }, 'POST https://api.github.com/repos/me/r/import/issues': { status: 202, body: {} } });
    await choose(page, { issueCount: 30 }); await page.evaluate(() => { __vm.importIssues(__vm.source); }); await step(page, 50); await page.evaluate(() => { __vm.getSourceProject('o', 'other'); }); const state = () => page.evaluate(() => [__vm.importBtnDisabled, __vm.importResult.count]); for (let i = 0; i < 24; i++) await step(page, 500); const middle = await state();
    await page.evaluate(() => { __routes['POST https://api.github.com/repos/me/r/import/issues'] = { status: 500, body: {} }; }); for (let i = 0; i < 8; i++) await step(page, 500); const done = await state(); const errors = await page.evaluate(() => __vm.importResult.errorData.length); await finish(page);
    assert.equal(middle[0], true, '보내는 중에 단추가 켜졌다'); assert.ok(middle[1] < 30); assert.equal(done[0], false, '모두 끝났는데 단추가 꺼져 있다'); assert.equal(done[1] + errors, 30);
  } },
  { name: '이전: 목록이나 라벨을 읽지 못하면 화면에 알리고 단추와 진행 막대를 되돌린다', run: async () => {
    const page = await openMigration({ ...GITHUB, 'GET https://api.github.com/user/repos': { status: 500, body: {} }, 'GET /migration/o/projects/p/labels': { status: 500, body: {} }, 'GET /migration/o/projects/p/posts': { status: 403, body: {} }, 'GET /migration/o/projects/p/milestones': { network: true } });
    const text = () => page.evaluate(() => __vm.systemMessages.join('\n')); const start = await text(); await choose(page, { issueCount: 1, postCount: 1, milestoneCount: 1 }); const seen = [];
    for (const run of ['importIssues', 'importPosts', 'importMilestones']) { const during = await page.evaluate((run) => { __np.length = 0; __vm[run](__vm.source); return __vm.importBtnDisabled; }, run); await step(page, 300); seen.push([run, during, await page.evaluate(() => [__vm.importBtnDisabled, __np.at(-1)])]); }
    const all = await text(); const unhandled = await page.evaluate(() => __unhandled); await finish(page);
    assert.match(start, /500 https:\/\/api\.github\.com\/user\/repos/); assert.deepEqual(seen, ['importIssues', 'importPosts', 'importMilestones'].map((n) => [n, true, [false, 'done']])); for (const u of ['500 /migration/o/projects/p/labels', '403 /migration/o/projects/p/posts', '/migration/o/projects/p/milestones']) assert.ok(all.includes(u), u + '\n' + all); assert.deepEqual(unhandled, []);
  } },
  { name: '이전: 마일스톤 만들기가 연결 오류나 403으로 실패해도 오류로 기록한다', run: async () => {
    for (const answer of [{ network: true }, { status: 403, body: { message: 'no' } }]) {
      const page = await openMigration({ ...GITHUB, 'GET /migration/o/projects/p/milestones': { body: { milestones: [{ milestone: { id: 1, title: 'v1' } }] } }, 'POST https://api.github.com/repos/me/r/milestones': answer }); await choose(page, { milestoneCount: 1 }); await page.evaluate(() => { __vm.importMilestones(); }); await step(page, 100); await step(page, 600);
      const r = await page.evaluate(() => ({ data: JSON.stringify(__vm.importResult.errorData), unhandled: __unhandled, disabled: __vm.importBtnDisabled })); await finish(page); assert.match(r.data, /v1/); assert.match(r.data, answer.network ? /-1/ : /403/); assert.deepEqual([r.unhandled, r.disabled], [[], false]);
    }
  } },
  { name: '이전: GitHub 계정을 읽기 전에 조직 저장소를 골라도 기존 자료와 관리자 여부를 확인한다', run: async () => {
    const page = await openMigration({ ...GITHUB, 'GET https://api.github.com/user/repos': { body: [] }, 'GET https://api.github.com/user': { hold: true, body: { login: 'me' } }, 'GET https://api.github.com/orgs/org/memberships/me': { body: { role: 'member' } } });
    const error = await page.evaluate(() => { try { __vm.setDestination({ owner: { login: 'org', type: 'Organization' }, name: 'r' }); return null; } catch (e) { return e.message; } }); await step(page, 50); const early = await page.evaluate(() => __calls.filter((c) => c.includes('/repos/org/r/')).length); await page.evaluate(() => { __release(); }); await step(page, 50); await step(page, 50); const warned = await page.evaluate(() => __vm.showNotAdminWarning); await finish(page);
    assert.deepEqual([error, early, warned], [null, 3, true]);
  } },
  { name: '이전: 콘솔 기록과 화면의 오류 자료에 GitHub 토큰이 없다', run: async () => {
    const page = await openMigration({ ...GITHUB, 'GET /migration/o/projects/p/posts': { body: { issues: [{ issue: { title: 't', body: 'b' } }] } }, 'POST https://api.github.com/repos/me/r/import/issues': { status: 500, body: {} } }); await choose(page, { postCount: 1 }); await page.evaluate(() => { __vm.importPosts(); }); await step(page, 50); await step(page, 600);
    const r = await page.evaluate(() => ({ log: __log.join('\n'), data: JSON.stringify(__vm.importResult.errorData) })); await finish(page); assert.ok(r.data.includes('500')); assert.ok(!r.log.includes('secret-token'), r.log.slice(0, 300)); assert.ok(!r.data.includes('secret-token'));
  } },
  { name: '체크리스트와 알림 대상: 응답이 JSON이 아니어도 번역된 안내를 띄우고, 저장하지 못한 체크와 원문을 되돌린다', run: async () => {
    const page = await open('<div class="form"><form action="/p"><textarea>- [ ] one\n- [x] two</textarea></form></div><div id="body"><div class="tasklist"></div><div class="markdown-wrap" data-allowed-update="true"><ul><li><input type="checkbox"></li><li><input type="checkbox" checked></li></ul></div></div>', ['lib/marked.js', 'lib/marked-yona.js', { content: 'yona.http = { ajax: () => Promise.reject({ status: 0, statusText: "", responseText: "" }) };' }, 'esm/Tasklist.js', 'esm/ReceiverList.js']);
    await page.click('input >> nth=0'); await wait(page, 60); const r = await page.evaluate(() => ({ checked: $('input').map((i, e) => e.checked).get(), text: $('textarea').val(), np: __np.at(-1) })); await page.evaluate(() => { findNotiReceiversHandler($('textarea'), '/r'); }); await wait(page); const n = await notes(page); await finish(page);
    assert.deepEqual(r, { checked: [false, true], text: '- [ ] one\n- [x] two', np: 'done' }); assert.equal(n.length, 2); n.forEach((m) => assert.match(m, /common\.refreshPage$/));
  } },
  { name: '쪽 번호: 지우고 새 번호를 칠 수 있고, 범위와 형식은 Enter를 눌렀을 때 맞춘다', run: async () => {
    const page = await open('<div id="p"></div>', ['esm/Pagination.js']); await page.evaluate(() => { window.__go = []; yona.Pagination.update($('#p'), 20, { url: '/list', current: 1, submit: (n) => __go.push(n) }); }); const press = async (...keys) => { for (const k of keys) await page.keyboard.press(k); };
    await page.focus('#p input'); await press('End', 'Backspace', '3'); const typed = [await page.inputValue('#p input'), await page.evaluate(() => __go.length)]; await press('Enter', 'Control+a', '9', '9', 'Enter', 'Control+a', '0', 'Enter', 'Control+a', '-', '2', 'Enter'); const r = await page.evaluate(() => [__go, document.querySelector('#p input').value]); await finish(page);
    assert.deepEqual(typed, ['3', 0]); assert.deepEqual(r, [['3', '20', '1'], '1']);
  } },
  { name: '내어쓰기: 줄 처음의 들여쓰기만 지우고, 지운 것이 없으면 커서를 옮기지 않는다', run: async () => {
    const page = await open('<textarea></textarea>', ['esm/KeyControl.js']); const run = (value, at) => page.evaluate(([value, at]) => { const t = document.querySelector('textarea'); t.value = value; t.setSelectionRange(at, at); _untab(t); return [t.value, t.selectionStart]; }, [value, at]);
    const r = [await run('hello', 5), await run('a    b', 6), await run('x\n    abc', 9), await run('    abc', 2)]; await finish(page); assert.deepEqual(r, [['hello', 5], ['a    b', 6], ['x\nabc', 5], ['abc', 0]]);
  } },
  { name: '제목 머리말: 선택 상자에 없는 라벨을 고르면 추가되었다고 알리지 않고 글자로 넣는다', run: async () => {
    const page = await open('<div id="title"></div><select id="labelIds" multiple><option value="1" selected>a</option></select>', ['esm/TitleHeadAutoCompletion.js']); const r = await page.evaluate(() => { new yonaTitleHeadModule({ target: '#title' }); const e = new CustomEvent('title-input-select', { cancelable: true, detail: { item: { id: 9, name: 'new', category: 'c' } } }); document.getElementById('title').dispatchEvent(e); return [e.defaultPrevented, $('#labelIds').val(), __notes.length]; }); await finish(page); assert.deepEqual(r, [false, ['1'], 0]);
  } },
  { name: '하위 이슈: 다른 프로젝트를 고르면 번역된 문구로 알리고 이름은 글자로 넣는다', run: async () => {
    const page = await open('<select id="targetProjectId"><option value="1">p1</option><option value="2">&lt;b&gt;p2</option></select><select id="parentId"><option value="0">-</option></select>', ['esm/Subtask.js']); await wait(page); await page.evaluate(() => { $('#targetProjectId').val('2').trigger('change'); }); const n = await notes(page); await finish(page); assert.deepEqual(n, ['issue.subtask.willMove|&lt;b&gt;p2']);
  } },
  { name: '하위 이슈: 다른 프로젝트를 고른 채 다시 그린 폼은 부모 선택을 숨기고, 현재 프로젝트로 돌아오면 있던 부모를 다시 고른다', run: async () => {
    const html = (target) => `<div class="subtask-wrap"><select id="targetProjectId"><option value="1">p1</option><option value="2" ${target}>p2</option></select><div class="subtask-parent"><select id="parentId"><option value="">-</option><option value="7" selected>#7</option></select></div></div>`;
    const state = (page) => page.evaluate(() => [$('#parentId').prop('disabled'), $('#parentId').is(':visible'), $('#parentId').val()]); const choose = (page, value) => page.evaluate((v) => { $('#targetProjectId').val(v).trigger('change'); }, value);
    const again = await open(html('selected'), ['esm/Subtask.js']); await wait(again); assert.deepEqual((await state(again)).slice(0, 2), [true, false]); await choose(again, '1'); assert.deepEqual(await state(again), [false, true, '7']); assert.deepEqual(await notes(again), []); await finish(again);
    const page = await open(html(''), ['esm/Subtask.js']); await wait(page); assert.deepEqual(await state(page), [false, true, '7']); await choose(page, '2'); assert.deepEqual((await state(page)).slice(0, 2), [true, false]); await choose(page, '1'); assert.deepEqual(await state(page), [false, true, '7']); await finish(page);
  } },
  { name: '대댓글: Esc는 누른 댓글의 입력란만 닫고, 키보드로 댓글에 들어오면 단추가 나타나 고를 수 있으며 나가면 사라진다', run: async () => {
    const one = (i) => `<li class="comment" id="c${i}"><a class="link" href="#x">작성자</a><button type="button" class="add-a-comment">답글</button><div class="child-comment-input-form"><textarea></textarea></div></li>`; const page = await open(`<style>.add-a-comment, .child-comment-input-form { display: none; }</style><ul>${one(1)}${one(2)}</ul><button id="end">끝</button>`, ['esm/SubComment.js']); await wait(page);
    await page.evaluate(() => { $('#c1 .add-a-comment, #c2 .add-a-comment').each((i, e) => e.click()); }); await page.focus('#c1 textarea'); await page.keyboard.press('Escape'); await wait(page); const open1 = await page.evaluate(() => ['c1', 'c2'].map((i) => $(`#${i} .child-comment-input-form`).css('display'))); await page.evaluate(() => { $('.child-comment-input-form').hide(); document.activeElement.blur(); $('.add-a-comment').finish().hide(); });
    await page.focus('#c2 .link'); await wait(page); await page.keyboard.press('Tab'); const reached = await page.evaluate(() => document.activeElement.className); await page.focus('#end'); await wait(page, 900); const left = await page.evaluate(() => $('#c2 .add-a-comment').css('display')); await finish(page); assert.deepEqual([open1, reached, left], [['none', 'block'], 'add-a-comment', 'none']);
  } },
  { name: '댓글 수정: 그 댓글의 답글 단추만 숨기고 취소하면 되돌린다', run: async () => {
    const one = (i) => `<li class="comment"><button data-toggle="comment-edit" data-comment-id="${i}">수정</button><div id="comment-editform-${i}" style="display:none"><textarea></textarea><button type="button" class="ybtn-cancel" data-comment-id="${i}">취소</button></div><div id="comment-body-${i}">본문</div><div class="add-a-comment">답글</div></li>`; const page = await open(`<ul id="comments">${one(1)}${one(2)}</ul>`, [{ content: 'window.temporarySaveHandler = () => {}; window.autosize = { update() {} };' }, 'esm/Comment.js']); await page.evaluate(() => { yona.Comment.init({}); });
    const shown = () => page.evaluate(() => $('.add-a-comment').map((i, e) => e.style.display !== 'none').get()); await page.click('[data-toggle=comment-edit] >> nth=0'); const editing = await shown(); await page.click('.ybtn-cancel >> nth=0'); const cancelled = await shown(); await finish(page); assert.deepEqual([editing, cancelled], [[false, true], [true, true]]);
  } },
  { name: '선택 상자: 목록 끝의 휠은 CSS로 막고, 소유자나 아이디가 없는 항목은 "und"로 찾아지지 않는다', run: async () => {
    const js = fs.readFileSync(path.join(JS, 'esm/ui/Select2.js'), 'utf8').replace(/\/\*[\s\S]*?\*\//g, ''); assert.ok(!js.includes('mousewheel'), 'mousewheel 처리기가 남아 있다'); assert.match(fs.readFileSync(path.join(ROOT, 'app/assets/stylesheets/scss/_override.scss'), 'utf8'), /\.select2-results__options:not\(\.select2-results__options--nested\) \{[^}]*overscroll-behavior: contain/);
    for (const [format, attr] of [['projects', 'data-owner'], ['user', 'data-login-id']]) { const page = await open(`<select id="s" data-format="${format}"><option value="1">alpha</option><option value="2" ${attr}="under">beta</option></select>`, ['lib/select2/select2.js', 'esm/ui/Select2.js']); const r = await page.evaluate(() => { const s = $('#s').data('select2') ? $('#s') : yona.ui.Select2('#s'); s.select2('open'); $('.select2-search__field').val('und').trigger('input'); return $('.select2-results__option[aria-selected], .select2-results__option--selectable').length; }); await finish(page); assert.equal(r, 1, format); }
  } },
  { name: '알림 상자: 전환이 일어나지 않아도 사라지고, 화면 낭독기가 읽는 영역에 뜬다', run: async () => {
    const page = await open('<div id="box"></div>', ['esm/ui/Toast.js']); await page.evaluate(() => { new yona.ui.Toast('#box').push('x', 20); }); await wait(page, 1300); const left = await page.evaluate(() => document.querySelectorAll('.toast').length); await finish(page); assert.equal(left, 0);
    assert.match(fs.readFileSync(path.join(ROOT, 'src/main/resources/templates/common/scripts.html'), 'utf8'), /<div id="yobiToasts"[^>]*role="status"/);
  } },
  { name: '한 번만 제출하는 폼: 되살린 화면이 아니라 다시 읽은 화면에서도 단추의 잠금을 푼다', run: async () => {
    const page = await open('<form data-submit-once><button type="submit" disabled>저장</button></form>', ['esm/ui/SubmitOnce.js']); const r = await page.evaluate(() => { window.dispatchEvent(new PageTransitionEvent('pageshow', { persisted: false })); return document.querySelector('button').disabled; }); await finish(page); assert.equal(r, false);
  } },
  { name: '요청 위조 방지: fetch에 URL 객체를 주어도 다른 출처에는 토큰을 보내지 않는다', run: async () => {
    const ctx = await (await launch()).newContext(); const page = await ctx.newPage(); await page.route('**/*', (r) => r.fulfill({ contentType: 'text/html', body: '<!doctype html>' })); await page.goto('http://csrf.test/'); await page.evaluate(() => { document.cookie = 'XSRF-TOKEN=tok'; window.__seen = []; window.fetch = (input, init) => { __seen.push(new Headers((init && init.headers) || input.headers || {}).get('X-XSRF-TOKEN')); return Promise.resolve(); }; }); await page.addScriptTag({ path: path.join(JS, 'common/yona.Csrf.js') });
    const seen = await page.evaluate(() => { fetch(new URL('https://other.test/x'), { method: 'POST' }); fetch(new URL('/x', location.href), { method: 'POST' }); fetch(new Request('https://other.test/x', { method: 'POST' })); fetch('/x', { method: 'POST' }); return __seen; }); await ctx.close(); assert.deepEqual(seen, [null, 'tok', null, 'tok']);
  } },
  { name: '셸 높이: 본문을 바꾼 뒤에도 새 본문의 높이가 달라지면 다시 맞춘다', run: async () => {
    buildTs(); const { page, ctx } = await openTs(`<div class="shell"><div class="shell-main"><p style="height:40px">본문</p></div></div><script type="module">import { initFill } from 'yona/shell/fill.js'; initFill(); window.__ready = true;</script>`); await page.setViewportSize({ width: 1280, height: 800 }); await page.waitForFunction(() => window.__ready); await page.evaluate(swapMain); await wait(page, 150);
    const min = () => page.evaluate(() => document.querySelector('.shell').style.minHeight); const short = await min(); await page.evaluate(() => { document.getElementById('next').style.height = '3000px'; }); await wait(page, 200); const long = await min(); assert.deepEqual(page.errors, []); await ctx.close(); assert.notEqual(short, ''); assert.equal(long, '');
  } },
  { name: '셸 서랍: 좁은 폭에서는 햄버거의 펼침 상태가 서랍을 따르고, 넓어지면 접기 상태로 돌아간다', run: async () => {
    buildTs(); const { page, ctx } = await openTs(`<button id="ham" class="shell-switcher-btn" data-shell-switcher>메뉴</button><nav class="shell-sidebar offcanvas-lg" id="side"></nav><script type="module">import { initShortcuts } from 'yona/shell/shortcuts.js'; import { initSidebar } from 'yona/shell/sidebar.js'; initShortcuts(); initSidebar(); window.__ready = true;</script>`); await page.setViewportSize({ width: 500, height: 800 }); await page.waitForFunction(() => window.__ready); await wait(page, 60);
    const expanded = () => page.getAttribute('#ham', 'aria-expanded'); const fire = (n) => page.evaluate((n) => { document.getElementById('side').dispatchEvent(new Event(n, { bubbles: true })); }, n); const seen = [await expanded()]; await fire('show.bs.offcanvas'); seen.push(await expanded()); await fire('hide.bs.offcanvas'); seen.push(await expanded()); await page.setViewportSize({ width: 1280, height: 800 }); await wait(page, 100); seen.push(await expanded()); assert.deepEqual(page.errors, []); await ctx.close(); assert.deepEqual(seen, ['false', 'true', 'false', 'true']);
  } },
  { name: '사용자 메뉴: 사이드바가 있는 화면에서 F를 누르면 기억한 탭의 바로가기를 보이고 검색란에 초점을 준다. 접힌 사이드바는 펴고 좁은 화면에서는 서랍을 연다', run: async () => {
    const html = `<style>[data-shell-view="home"] .right-menu, html[data-sidebar="collapsed"] .right-menu { display: none; }</style><button data-shell-sidebar-toggle>접기</button><nav class="gnb-usermenu-dropdown"></nav><nav class="shell-sidebar" data-shell-view="home"><button data-shell-switch="myOrganizationList">즐겨찾기</button><button data-shell-switch="myProjectList">프로젝트</button><div class="right-menu"><input class="search-input project-search"></div></nav>`;
    for (const [tab, collapsed, width] of [[null, false, 1280], ['myProjectList', true, 1280], ['myProjectList', false, 800]]) {
      const page = await open(html, [STORAGE, { content: `window.UsermenuUrl = "/um"; window.UsermenuGetFoveriteProjectsUrl = "/fl"; yona.http = { get: (u) => Promise.resolve(u === "/fl" ? { projectIds: [] } : "") }; ${tab ? `localStorage.setItem("sidebarActiveMenu", "${tab}");` : ''}
        window.__pressed = []; window.bootstrap = { Offcanvas: { getOrCreateInstance: () => ({ show() { window.__pressed.push('drawer'); setTimeout(() => { const nav = document.querySelector('.shell-sidebar'); nav.tabIndex = -1; nav.focus(); nav.dispatchEvent(new Event('shown.bs.offcanvas')); }, 30); } }) } };
        document.querySelectorAll('[data-shell-switch]').forEach((b) => b.addEventListener('click', () => { window.__pressed.push(b.dataset.shellSwitch); document.querySelector('.shell-sidebar').dataset.shellView = 'shortcuts'; }));
        document.querySelector('[data-shell-sidebar-toggle]').addEventListener('click', () => { window.__pressed.push('expand'); document.documentElement.removeAttribute('data-sidebar'); });` }, 'esm/Usermenu.js']);
      await page.setViewportSize({ width, height: 700 }); await wait(page); if (collapsed) await page.evaluate(() => document.documentElement.setAttribute('data-sidebar', 'collapsed'));
      await page.keyboard.press('f'); await wait(page); const r = await page.evaluate(() => [window.__pressed, document.activeElement.className, document.querySelector('.search-input').value]);
      await finish(page); assert.deepEqual(r, [[...(collapsed ? ['expand'] : []), ...(width < 992 ? ['drawer'] : []), tab || 'myOrganizationList'], 'search-input project-search', '']);
    }
  } },
  { name: '댓글 수정: 단추가 나타나는 중에 수정을 누르면 답글 단추가 다시 나타나지 않고, 수정하는 동안에는 미리보기 탭에서도 나타나지 않는다', run: async () => {
    const page = await open(`<style>.add-a-comment, .new-issue-by, .share-link, #comment-editform-1 { display: none; }</style><ul id="comments"><li class="comment"><p>글</p><button data-toggle="comment-edit" data-comment-id="1">수정</button><div id="comment-editform-1"><div class="textarea-box"><textarea></textarea></div><button type="button" class="ybtn-cancel" data-comment-id="1">취소</button></div><div id="comment-body-1">본문</div><span class="new-issue-by">이슈로</span><button class="add-a-comment">답글</button></li></ul><p id="out">밖</p>`,
      [{ content: 'window.temporarySaveHandler = () => {}; window.autosize = { update() {} };' }, 'esm/SubComment.js', 'esm/Comment.js']); await page.evaluate(() => { yona.Comment.init({}); }); await wait(page);
    const shown = () => page.evaluate(() => $('.add-a-comment').css('display') !== 'none'); const out = [];
    await page.hover('.comment p'); await page.click('[data-toggle=comment-edit]'); await wait(page, 700); out.push(await shown());
    await page.evaluate(() => { $('.textarea-box').hide(); }); await page.hover('#out'); await wait(page, 500); await page.hover('.comment p'); await wait(page, 500); out.push(await shown());
    await page.evaluate(() => { $('.textarea-box').show(); $('.ybtn-cancel').trigger('click'); }); await wait(page, 500); out.push(await shown()); await page.hover('#out'); await wait(page, 500); out.push(await shown());
    await finish(page); assert.deepEqual(out, [false, false, true, false]);
  } },
];

/** 풀 리퀘스트 작성 화면을 연다. [draft]가 있으면 임시 저장 처리기가 그 글을 되살린다. */
async function openWrite(draft = null) {
  const page = await open('<form class="nm"><input id="title"><textarea data-editor-mode="content-body"></textarea><input id="fp" value="1"><input id="tp" value="2"><input id="fb" value="first"><input id="tb" value="main"></form><span id="numOfCommits"></span><div id="status"></div><div id="__commits"></div>',
    [{ content: 'window.__sent = []; yona.http = { ajax: (u, o) => new Promise((ok, bad) => __sent.push({ ok, bad, data: o.data })) }; yona.Files = { getUploader: () => null }; window.temporarySaveHandler = (t) => { if (window.__draft) t.val(window.__draft); };' }]);
  await page.evaluate((d) => { window.__draft = d; }, draft); await page.addScriptTag({ content: classicFromEsm('esm/service/git.Write.js') });
  await page.evaluate(() => { new yona.git.Write({ mergeResultURL: '/mr', fromProject: $('#fp'), toProject: $('#tp'), fromBranch: $('#fb'), toBranch: $('#tb'), state: 'OPEN' }); }); return page;
}

/** 라벨 편집 화면을 연다. 이름과 분류에 큰따옴표가 있다. */
async function openLabels() {
  const page = await open(`<form id="f" action="/labels"><input name="category"><input name="name"><input name="color" value="#ff0000"></form>
<div id="list"><div class="category-wrap" data-category-name="분&quot;류"><span class="issue-label" data-label-name="있&quot;음"></span><button class="upd" data-update-uri="/l/1" data-label-name="있&quot;음" data-label-color="#0000ff" data-category-id="9">수정</button><button class="cat" data-category-update-uri="/c/9" data-category-id="9" data-category-name="분&quot;류" data-category-is-exclusive="true">분류</button></div></div>
<div id="ecat"><input name="name"><select name="isExclusive"><option value="true">t</option></select><button class="btnSubmit">저장</button></div><div id="elab"><select name="category.id"><option value="9">분"류</option></select><input name="name"><input name="color"><button class="btnSubmit">저장</button></div>`,
  [{ content: 'window.__sent = []; window.__modal = []; yona.http = { ajax: (u, o) => new Promise((ok, bad) => __sent.push({ u, o, ok, bad })) }; yona.ui = { Typeahead: function () {} }; window.bootstrap = { Modal: { getOrCreateInstance: (e) => ({ show: () => __modal.push("show " + e.id), hide: () => __modal.push("hide " + e.id) }) } }; $.fn.select2 = function () { return [{ text: this.find("option:selected").text() }]; };' }, 'esm/service/issue.LabelEditor.js']);
  await page.evaluate(() => { new yona.issue.LabelEditor({ list: '#list', form: '#f', editCategoryForm: '#ecat', editLabelForm: '#elab' }); }); return page;
}

/** 프로젝트 구성원 화면을 연다. 역할 메뉴는 실제 드롭다운이다. */
async function openMembers() {
  const roles = [[1, '관리자'], [2, '구성원'], [3, '손님']].map(([v, t]) => `<li data-value="${v}"${v === 1 ? ' data-selected="true"' : ''}><a data-action="apply" data-href="/r" data-loginId="kim" class="dropdown-item">${t}</a></li>`).join('');
  const page = await open(`<form id="addNewMember" action="/m"><input id="loginId"></form><div class="members"><div class="btn-group" data-name="roleof-kim"><button><span class="d-label"></span></button><ul class="dropdown-menu">${roles}</ul></div></div>`,
    [{ content: 'window.__sent = []; $yona.sendForm = (o) => __sent.push(o); yona.http = { ajax: () => Promise.reject(window.__fail) };' }, 'esm/ui/Dropdown.js', 'esm/ui/Typeahead.js', 'esm/service/project.Member.js']);
  await page.evaluate(() => { new yona.ui.Dropdown({ elContainer: '.btn-group' }); new yona.project.Member({ sActionURL: '/u' }); }); return page;
}

async function openSetting() {
  const page = await open('<form id="saveSetting"><input id="project-name"><button id="save" type="button">저장</button><input type="checkbox" id="menuSettingCode" checked><input type="checkbox" id="menuSettingPullRequest" checked><input type="checkbox" id="menuSettingReview" checked><div id="reviewerCountSettingPanel"></div><div id="defaultBranceSettingPanel"></div><div id="subMenuProjectChangeVCS"></div></form>', ['esm/service/project.Setting.js']);
  await page.evaluate(() => { new yona.project.Setting({}); }); return page;
}

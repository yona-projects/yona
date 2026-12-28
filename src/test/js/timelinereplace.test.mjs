// 이슈 보기의 타임라인을 새 HTML로 바꾼 뒤에도 그 안의 단추와 입력란이 동작하고, 쓰던 글이 남는지 확인한다.
// 실제 모듈(SubComment, Tasklist, CommentAttachmentsUpdate, Comment, issue.View)과 실제 템플릿(`issue/view.html`, `common/scripts.html`)의 인라인 스크립트를 함께 돌린다.
import assert from 'node:assert/strict';
import { pageWith, templateSnippet } from './harness.mjs';

const comment = (id, body = '- [ ] 할 일') => `<li class="comment" id="comment-${id}"><div class="media-body">
  <button type="button" class="comment-translate" data-comment-id="${id}">번역</button><button type="button" class="edit" data-toggle="comment-edit" data-comment-id="${id}">수정</button>
  <div id="comment-editform-${id}" class="comment-update-form"><form action="/c/${id}" onsubmit="return false"><div class="textarea-box"><textarea name="contents" class="editorSeries content" data-editor-mode="update-comment-body" id="editor-contents-${id}">${body}</textarea></div>
    <button type="button" class="add-task-list-button">체크리스트</button><input type="file" class="file-upload__input" multiple><input type="hidden" class="temporaryUploadFiles" value=""><div class="attachment-files"></div>
    <button type="button" class="ybtn-cancel" data-comment-id="${id}">취소</button><div class="notification-receiver" style="display:none"><span class="notification-receiver-list"></span></div></form></div>
  <div id="comment-body-${id}"><div class="tasklist"><span class="done-counter"></span><div class="bar red"></div></div>
    <div class="comment-body markdown-wrap" data-allowed-update="true"><ul><li><input type="checkbox"> 할 일</li></ul><p><a class="out" href="https://example.com/">밖</a></p><pre><code class="language-js">let a</code></pre></div></div></div>
  <div class="add-a-comment" style="display:none">대댓글</div><div class="child-comment-input-form"><form action="/c" onsubmit="return false"><input class="parentCommentId" type="hidden" value="${id}"><textarea class="editorSeries reply" name="contents"></textarea><div class="notification-receiver"><span class="notification-receiver-list"></span></div></form></div></li>`;
const list = (ids, event = '') => `<ul class="comments">${ids.map((i) => comment(i)).join('')}${event}</ul>`;
const EVENT = '<li class="event"><span class="label" style="background-color:#ffffff">라벨</span> 붙임</li>';

const HTML = `<style>.child-comment-input-form,.comment-update-form{display:none}</style><div class="issue-info"><select data-toggle="select2" name="milestone.id"><option value="1">m</option><option value="2">n</option></select></div>
<div id="comments"><div id="timeline"><div class="timeline-list">${list([1, 2])}</div></div><form id="comment-form"><textarea data-editor-mode="comment-body"></textarea></form></div><div id="upload"></div><div id="comment-delete-modal"></div><button id="comment-delete-confirm"></button>`;

/** 인라인 스크립트의 Thymeleaf 표현을 빈 글자로 바꾼다. */
const plain = (code) => code.replace(/"\[\[[^\n"]*?\]\]"/g, '""').replace(/\[\[[@$#][^\n]*?\}\]\]/g, '""').replace(/\[\(\$\{[^\n]*?\}\)\]/g, 'me');
const inline = (file, from) => plain(templateSnippet(file, from, '</script>'));

const STUBS = `
  window.Messages = function (k) { return k; };
  window.NProgress = { start() {}, done() {}, set() {} };
  window.autosize = (el) => { $(el).each(function () { this.dataset.autosize = '1'; }); }; autosize.update = () => {};
  window.tippy = () => {}; window.hljs = { highlightElement: (el) => { el.dataset.highlighted = 'yes'; }, configure() {}, highlightAll() {}, getLanguage: () => true };
  window.bootstrap = { Tooltip: { getOrCreateInstance: () => ({ show() {} }) }, Popover: { getOrCreateInstance() {} }, Modal: { getOrCreateInstance: () => ({ show() {} }) } };
  window.__drafts = []; window.temporarySaveHandler = (el) => { el.each(function () { window.__drafts.push(this.id); }); };
  window.yonaAssgineeModule = window.yonaIssueSharerModule = window.detectPageChange = function () {};
  window.__mention = []; window.__receivers = [];
  window.findNotiReceiversHandler = (el) => window.__receivers.push('on ' + (el[0].id || el[0].className)); window.unbindFindNotiReceiversHandler = () => {};
  yona.Files = { init() {}, getUploader: () => null }; yona.Attachments = function () {}; yona.Request = { bind() {} };
  yona.ShortcutKey = { attach() {}, setKeymapLink() {} }; yona.OriginalMessage = { hide() {} };
  yona.Mention = (o) => window.__mention.push($(o.target, o.root || document).map((i, e) => e.id || e.className).get());
  yona.ui = { Dropdown: function () {}, Elevator: { init() {} } };
  yona.ui.Select2 = { selectionChanges: () => ({ added: [], removed: [] }), revertChanges() {}, restoreValue() {} };
  window.__ajax = []; window.__posts = []; window.__timeline = '';
  yona.http = {
    ajax: (a, b) => { const o = typeof a === 'string' ? Object.assign({ url: a }, b) : a; window.__ajax.push(o); const p = Promise.resolve(o.url === '/files' ? { id: 9, name: 'a.txt', url: '/f/9', mimeType: 'text/plain', size: 1 } : { translated: '번역됨' }); p.done = (f) => { p.then(f); return p; }; p.fail = () => p; return p; },
    get: () => Promise.resolve(window.__timeline), post: (u) => { window.__posts.push(u); return Promise.resolve(); } };
`;

async function open() {
  const page = await pageWith({ stubs: false, html: HTML, scripts: ['lib/mustache.js', 'common/yona.Common.js', 'lib/marked.js', 'lib/marked-yona.js', { content: STUBS },
    'esm/Markdown.js', 'esm/Tasklist.js', 'esm/SubComment.js', 'esm/EventLabel.js', 'esm/CommentAttachmentsUpdate.js', 'esm/Comment.js', 'esm/service/issue.View.js'] });
  await page.evaluate(() => { $yona.notify = () => {}; $yona.alert = () => {}; $yona.showAlert = (m) => { (window.__alerts = window.__alerts || []).push(m); }; window.yonaContextPath = '';
    window.initContent = undefined; $yona.loadModule = (name, o) => { new (name.split('.').reduce((n, k) => n[k], yona))(o); }; yona.Comment.init({ sContainer: '#comments' }); });
  await page.addScriptTag({ content: inline('common/scripts.html', '$(document).ready(function(){\n        // tooltip') });
  await page.addScriptTag({ content: inline('issue/view.html', '$(function(){\n        // yona.issue.View') });
  await page.evaluate(() => { window.__mention = []; window.__drafts = []; });
  assert.deepEqual(page.errors, []);
  return page;
}
/** 오른쪽 정보창의 값을 바꿔 타임라인을 [html]로 갈게 한다. */
async function replace(page, html, expectReplaced = true) {
  await page.evaluate((h) => { window.__timeline = h; window.__old = document.querySelector('.timeline-list'); $('.issue-info select').val('2').trigger('change'); }, html);
  await page.waitForTimeout(800);
  assert.equal(await page.evaluate(() => window.__old !== document.querySelector('.timeline-list')), expectReplaced, '타임라인 교체 여부');
}
const visible = (page, sel) => page.locator(sel).first().isVisible();

export const tests = [
  { name: '타임라인 교체 뒤: 댓글에 마우스를 올리면 대댓글 단추가 나오고 누르면 입력란이 열린다', run: async () => {
    const page = await open(); await replace(page, list([1, 2], EVENT));
    await page.hover('#comment-1 .media-body'); await page.waitForTimeout(400);
    assert.equal(await visible(page, '#comment-1 .add-a-comment'), true, '대댓글 단추'); await page.click('#comment-1 .add-a-comment');
    assert.equal(await visible(page, '#comment-1 .child-comment-input-form'), true, '입력란'); assert.deepEqual(page.errors, []); await page.close();
  } },
  { name: '타임라인 교체 뒤: 체크 상자를 누르면 서버에 저장하고 개수를 센다', run: async () => {
    const page = await open(); await replace(page, list([1, 2], EVENT));
    assert.equal(await page.locator('#comment-2 .done-counter').textContent(), '(0/1)');
    await page.click('#comment-2 .markdown-wrap input'); await page.waitForTimeout(50);
    const patch = (await page.evaluate(() => window.__ajax)).filter((o) => o.method === 'PATCH');
    assert.deepEqual(patch.map((o) => [o.url, JSON.parse(o.data).content]), [['/c/2', '- [x] 할 일']]); await page.close();
  } },
  { name: '타임라인 교체 뒤: 댓글 수정에서 고른 파일을 한 번 올린다', run: async () => {
    const page = await open(); await replace(page, list([1, 2], EVENT)); await page.click('#comment-1 .edit');
    await page.setInputFiles('#comment-1 .file-upload__input', { name: 'a.txt', mimeType: 'text/plain', buffer: Buffer.from('x') }); await page.waitForTimeout(50);
    assert.equal((await page.evaluate(() => window.__ajax.filter((o) => o.url === '/files').length)), 1);
    assert.equal(await page.locator('#comment-1 .temporaryUploadFiles').inputValue(), '9'); await page.close();
  } },
  { name: '타임라인 교체 뒤: 수정 입력란의 초안 저장, 멘션, 수신자 미리 보기, 번역 단추가 붙는다', run: async () => {
    const page = await open(); await replace(page, list([1, 2], EVENT));
    assert.deepEqual(await page.evaluate(() => window.__drafts), ['editor-contents-1', 'editor-contents-2'], '초안 저장');
    assert.deepEqual(await page.evaluate(() => window.__mention), [['editor-contents-1', 'editorSeries reply', 'editor-contents-2', 'editorSeries reply']], '멘션은 새 입력란에만');
    await page.click('#comment-1 .edit'); await page.focus('#editor-contents-1'); assert.deepEqual(await page.evaluate(() => window.__receivers), ['on editor-contents-1']);
    await page.click('#comment-2 .comment-translate'); await page.waitForTimeout(50); assert.equal(await page.locator('#comment-2 .markdown-wrap').textContent(), '번역됨'); await page.close();
  } },
  { name: '타임라인 교체 뒤: 공통 처리(바깥 링크의 새 창, 체크리스트 추가 단추, 입력란 높이, 코드 색, 라벨 글자색)가 붙는다', run: async () => {
    const page = await open(); await replace(page, list([1, 2], EVENT)); await page.click('#comment-1 .edit');
    assert.equal(await page.getAttribute('#comment-1 a.out', 'target'), '_blank'); assert.equal(await page.getAttribute('#editor-contents-1', 'data-autosize'), '1');
    await page.click('#comment-1 .add-task-list-button'); assert.equal((await page.inputValue('#editor-contents-1')).match(/Todo/g).length, 3, '한 번만 넣는다');
    assert.equal(await page.getAttribute('#comment-1 pre code', 'data-highlighted'), 'yes'); assert.match(await page.getAttribute('.event .label', 'class'), /dimgray|white/); await page.close();
  } },
  { name: '타임라인 교체: 수정하던 댓글과 쓰던 대댓글은 내용, 올린 파일, 초점, 커서가 그대로 남고 나머지는 새로 바뀐다', run: async () => {
    const page = await open(); await page.click('#comment-1 .edit'); await page.fill('#editor-contents-1', '고치던 글');
    await page.setInputFiles('#comment-1 .file-upload__input', { name: 'a.txt', mimeType: 'text/plain', buffer: Buffer.from('x') }); await page.waitForTimeout(50);
    const edited = await page.inputValue('#editor-contents-1'); assert.match(edited, /고치던 글/);
    await page.hover('#comment-2 .media-body'); await page.waitForTimeout(400); await page.click('#comment-2 .add-a-comment'); await page.keyboard.type('대댓글 쓰는 중'); await page.keyboard.press('ArrowLeft');
    await replace(page, list([1, 2, 3], EVENT));
    assert.equal(await page.inputValue('#editor-contents-1'), edited); assert.equal(await visible(page, '#editor-contents-1'), true); assert.equal(await visible(page, '#comment-body-1'), false, '본문은 숨은 채이다');
    assert.equal(await page.locator('#comment-1 .temporaryUploadFiles').inputValue(), '9'); assert.equal(await page.inputValue('#comment-2 .reply'), '대댓글 쓰는 중'); assert.equal(await visible(page, '#comment-2 .reply'), true);
    assert.deepEqual(await page.evaluate(() => [document.activeElement.className, document.activeElement.selectionStart]), ['editorSeries reply', 7]);
    assert.deepEqual(await page.evaluate(() => [$('#comment-3').length, $('.event').length, $('[id="editor-contents-1"]').length]), [1, 1, 1]);
    // 옮긴 요소의 처리기는 그대로이고 두 번 걸리지 않는다
    await page.setInputFiles('#comment-1 .file-upload__input', { name: 'b.txt', mimeType: 'text/plain', buffer: Buffer.from('x') }); await page.waitForTimeout(50);
    assert.equal(await page.evaluate(() => window.__ajax.filter((o) => o.url === '/files').length), 2); await page.click('#comment-1 .ybtn-cancel'); assert.equal(await visible(page, '#comment-body-1'), true);
    assert.deepEqual(page.errors, []); await page.close();
  } },
  { name: '타임라인 교체: 수정하던 댓글이 그 사이 지워졌으면 바꾸지 않고 쓰던 글을 남긴다', run: async () => {
    const page = await open(); await page.click('#comment-1 .edit'); await page.fill('#editor-contents-1', '고치던 글');
    await replace(page, list([2], EVENT), false); assert.equal(await page.inputValue('#editor-contents-1'), '고치던 글'); assert.equal(await visible(page, '#editor-contents-1'), true); await page.close();
  } },
  { name: '풀 리퀘스트의 타임라인 교체 뒤: 나를 부른 댓글과 링크를 다시 강조한다', run: async () => {
    const code = plain(templateSnippet('pullrequest/view.html', '        // detect comment which contains mention at me', '    });\n</script>').replace(/\/\*\[\[\$\{currentUser\.pureName\}\]\]\*\/ ""/, '"kim"'));
    const event = '<li class="comment"><div class="comment-body">안녕 <a class="user-link" href="/kim">kim</a> <a class="user-link" href="/lee">lee</a></div></li>';
    const page = await pageWith({ stubs: false, html: `<ul id="comments">${event}</ul>`, scripts: ['lib/mustache.js', 'common/yona.Common.js', { content: code }] });
    const marked = () => page.evaluate(() => [$('.mentioned').length, $('.user-link.me').map((i, e) => e.textContent).get()]);
    const before = await marked(); await page.evaluate((html) => { const root = document.getElementById('comments'); root.innerHTML = html; yona.content.contentReplaced(root); }, event);
    assert.deepEqual([before, await marked()], [[1, ['kim']], [1, ['kim']]]); assert.deepEqual(page.errors, []); await page.close();
  } },
];

// 화면 스크립트가 드문 값과 상태(따옴표가 든 경로, 특수 문자가 든 이름, 하위 경로 배포, 두 번 누르기, 늦은 타이머)에서도 바르게 동작하는지 확인한다.
import assert from 'node:assert/strict';
import { pageWith, classicFromEsm, templateSnippet, FAKE_XHR } from './harness.mjs';

const MESSAGES = { content: 'window.Messages = function (k) { return [].slice.call(arguments).join("|"); }; window.__notes = [];' };
const NOTES = { content: '$yona.notify = function (m, d, t) { window.__notes.push(t ? [t, m] : m); }; $yona.alert = $yona.showAlert = $yona.notify; yona.Files = { getUploader() { return null; }, init() {} }; yona.Attachments = function () {}; yona.CodeCommentThread = { init() {} };' };
const real = ['lib/mustache.js', MESSAGES, 'common/yona.Common.js', NOTES];
const open = (html, scripts, extra = ';') => pageWith({ stubs: false, html, scripts: [...real, { content: extra }, ...scripts] });
const done = async (page) => { assert.deepEqual(page.errors, []); await page.close(); };

const SVN_HTML = '<div class="diff-wrap"><input type="checkbox" id="toggle-comments" checked><div id="commit"></div><div class="diff-body"></div></div><ul class="comments"></ul><div id="minimap"><div class="minimap-wrap" style="height:200px"><div class="minimap-curr"></div><div class="minimap-links"></div></div></div>';
const svnDiff = (path, body) => `Index: ${path}\n===================================================================\n--- ${path}\t(revision 1)\n+++ ${path}\t(revision 2)\n${body}`;
async function svn(diff, options = {}, html = SVN_HTML) {
  const page = await open('<style>.comments{display:none}.show-comments .comments{display:table-row}</style>' + html, ['esm/service/code.SvnDiff.js']);
  await page.evaluate(([d, o]) => { $('#commit').text(d); new yona.code.SvnDiff(Object.assign({ sCodeURL: '/o/p/code', sCommitId: '2', sParentCommitId: '1' }, o)); }, [diff, options]);
  return page;
}

const diffTable = () => `<table class="diff-container"><tbody><tr id="r1" data-line="1" data-type="add" data-side="B"><td class="code"><pre>hello</pre></td></tr></tbody></table>`;
const PATHS = [`it's.txt`, 'a"b.txt', '2024', 'a\\b.txt'];

export const tests = [
  { name: '코드 리뷰: 경로에 따옴표가 있거나 숫자뿐이어도 고른 블록을 표시하고 댓글 상자를 그 줄에 연다', async run() {
    for (const path of PATHS) {
      const page = await open(`<div class="codediff-wrap"><div class="diffs-wrap"><div class="diff-body" id="c">${diffTable()}<button class="btnPop" style="display:none">댓글</button></div></div></div>`, ['esm/CodeCommentBlock.js', 'esm/service/code.Diff.js']);
      const r = await page.evaluate((path) => {
        document.querySelector('table').setAttribute('data-file-path', path); window.__shown = []; yona.CodeCommentBox = { init() {}, show(tr) { window.__shown.push(tr[0] && tr[0].id); }, isVisible: () => false, hide() {}, height: () => 0, offset: () => ({ top: 0 }) };
        new yona.code.Diff({ bCommentable: true });
        const pre = document.querySelector('pre').firstChild; const range = document.createRange(); range.setStart(pre, 0); range.setEnd(pre, 3); getSelection().removeAllRanges(); getSelection().addRange(range); $('pre').trigger('mouseup');
        const info = yona.CodeCommentBlock.getData(); let error = null; try { yona.CodeCommentBlock.block(info); } catch (e) { error = e.message; } const block = $('[data-toggle=comment-block]').text(); yona.CodeCommentBlock.unblock(); if (!error) { $('.btnPop').trigger('click'); } return { error, block, shown: window.__shown };
      }, path);
      assert.deepEqual(r, { error: null, block: 'hel', shown: ['r1'] }, path); await done(page);
    }
  } },
  { name: '코드 리뷰: 댓글 상자를 닫으면 숨긴 답글 단추 줄이 오류 없이 한 번만 되돌아온다', async run() {
    const page = await open('<div class="codediff-wrap"><div class="diffs-wrap"><div class="thread-actrow"><button class="btn-thread">답글</button></div></div></div>', ['esm/service/code.Diff.js'], 'yona.CodeCommentBox = { init() {}, show() {}, hide() {} }; yona.CodeCommentBlock = { init() {}, unblock() {} };');
    const r = await page.evaluate(() => { new yona.code.Diff({ bCommentable: true }); const row = $('.thread-actrow'); $('.thread-actrow button').trigger('click'); const hidden = row.css('display'); $(window).trigger('CodeCommentBox:afterhide'); const back = row.css('display'); row.hide(); $(window).trigger('CodeCommentBox:afterhide'); return [hidden, back, row.css('display')]; });
    assert.deepEqual(r, ['none', 'block', 'none']); await done(page);
  } },
  { name: '메일 원문 접기: 단추를 여러 번 눌러도 누를 때마다 보임이 한 번 바뀐다', async run() {
    const page = await open('<div id="m"><p>새 글</p><p>----Original Message----</p><p class="old">옛 글</p></div>', ['esm/OriginalMessage.js']);
    const r = await page.evaluate(() => { yona.OriginalMessage.hide($('#m')); const b = document.querySelector('#m button'); let calls = 0; const show = $.fn.show; const hide = $.fn.hide; const toggle = $.fn.toggle; $.fn.show = function () { calls++; return show.apply(this, arguments); }; $.fn.hide = function () { calls++; return hide.apply(this, arguments); }; $.fn.toggle = function () { calls++; return toggle.apply(this, arguments); };
      const seen = []; for (let i = 0; i < 6; i++) { b.click(); seen.push($('.old').css('display')); } return { seen, calls }; });
    assert.deepEqual(r, { seen: ['block', 'none', 'block', 'none', 'block', 'none'], calls: 6 }); await done(page);
  } },
  { name: '첨부: 올렸다가 지운 파일의 번호는 폼에 남지 않는다. 없앤 업로더는 늦게 온 응답과 붙여넣기에 반응하지 않는다', async run() {
    const page = await pageWith({ html: '<form id="f"><div id="c"><ul class="attached-files"></ul><textarea id="t"></textarea></div></form>', scripts: [{ content: FAKE_XHR }, { content: '$yona.formatFileSize = String; $yona.notify = function (m) { (window.__n = window.__n || []).push(m); }; $yona.sendForm = function (o) { o.fOnLoad(); };' }, 'esm/Files.js', 'esm/Attachments.js'] });
    const r = await page.evaluate(() => {
      yona.Files.init({ sUploadURL: '/up' }); const make = () => new yona.Attachments({ elContainer: $('#c')[0], elTextarea: $('#t')[0], sUploaderId: 'ns', sTplFileItem: '<li class="attached-file"><b class="name"></b><i class="btn-delete">x</i><div class="progress"><div class="bar"></div></div></li>' });
      const attachments = make(); const up = (i, id) => { yona.Files.uploadFile(new File(['x'], 'a.txt'), 'ns'); if (id) window.__xhrs[i].finish(200, 'OK', 'application/json', JSON.stringify({ id, name: 'a.txt', url: '/files/' + id, mimeType: 'text/plain', size: 1 })); };
      up(0, 7); up(1, 8); $('.attached-file[data-id=7] .btn-delete').trigger('click'); const ids = $('[name=temporaryUploadFiles]').val();
      up(2); attachments.destroy(); let error = null; try { window.__xhrs[2].finish(200, 'OK', 'application/json', JSON.stringify({ id: 9, name: 'b', url: '/files/9', mimeType: 'text/plain', size: 1 })); } catch (e) { error = e.message; }
      return { ids, error };
    });
    assert.deepEqual(r, { ids: '8', error: null }); await done(page);
  } },
  { name: 'Subversion 차이: 끝 줄바꿈 안내 줄은 번호를 올리지 않고 댓글을 달 수 없는 줄로 그린다', async run() {
    const page = await svn(svnDiff('a.txt', '@@ -1 +1 @@\n-old\n\\ No newline at end of file\n+new\n\\ No newline at end of file\n'), { bCommentable: true }, SVN_HTML + '<div id="comment-form">폼</div>');
    const rows = await page.evaluate(() => $('table.diff-container tr').map((i, e) => [[e.dataset.type || '-', e.dataset.line || '-', $(e).text().includes('No newline')]]).get());
    assert.deepEqual(rows, [['-', '-', false], ['remove', '1', false], ['-', '-', true], ['add', '1', false], ['-', '-', true]]); await done(page);
  } },
  { name: 'Subversion 차이: 파일 링크는 경로의 특수 문자를 인코딩하고 새 탭으로 연다', async run() {
    const page = await svn(svnDiff('dir/a#1 50%.txt', '@@ -1 +1 @@\n-a\n+b\n'));
    const links = await page.evaluate(() => $('.diff-partial-commit-id a').map((i, e) => [[e.getAttribute('href'), e.target]]).get());
    assert.deepEqual(links, [['/o/p/code/1/dir/a%231%2050%25.txt', '_blank'], ['/o/p/code/2/dir/a%231%2050%25.txt', '_blank']]); await done(page);
  } },
  { name: '차이 화면: 댓글 보기를 끄면 문서 높이가 바뀌어도 미니맵이 숨은 채로 있고 다시 켜면 나온다(Subversion과 Git)', async run() {
    const html = SVN_HTML.replace('<ul class="comments"></ul>', '<ul class="comments"><li class="comment" id="comment-1" style="height:300px">댓글</li></ul>').replace('<div class="diff-body"></div>', '<div class="diff-body"><table class="diff-container show-comments"></table></div>');
    for (const [file, name] of [['esm/service/code.SvnDiff.js', 'SvnDiff'], ['esm/service/code.Diff.js', 'Diff']]) {
      const page = await open(html, [file]);
      const r = await page.evaluate(async (name) => { new yona.code[name]({ sCodeURL: '/c' }); const frame = () => new Promise((x) => setTimeout(x, 80)); const shown = () => $('#minimap').css('display') !== 'none'; await frame(); const out = [shown()]; const t = document.getElementById('toggle-comments');
        t.click(); const tall = document.createElement('div'); tall.style.height = '3000px'; document.body.appendChild(tall); await frame(); out.push(shown()); t.click(); await frame(); out.push(shown()); return out; }, name);
      assert.deepEqual(r, [true, false, true], file); await done(page);
    }
  } },
  { name: 'Subversion 차이: 댓글을 쓸 수 없으면 줄 번호를 눌러도 빈 줄이 생기지 않는다', async run() {
    const page = await svn(svnDiff('a.txt', '@@ -1 +1 @@\n-a\n+b\n'), { bCommentable: false });
    const r = await page.evaluate(() => { const before = $('table.diff-container tr').length; $('td.linenum').last().trigger('click'); return $('table.diff-container tr').length - before; }); assert.equal(r, 0); await done(page);
  } },
  { name: '이슈 보기: 타임라인을 읽는 중에 온 갱신 요청은 끝난 뒤 한 번 더 읽는다', async run() {
    const page = await open('<div class="issue-info"><select data-toggle="select2" name="a"><option>1</option><option>2</option></select></div><div id="timeline"><div class="timeline-list"></div></div>', ['esm/service/issue.View.js']);
    const n = await page.evaluate(async () => {
      const waiting = []; let gets = 0; yona.ui = { Select2: { selectionChanges: () => null } }; yona.Markdown = { enableMarkdown() {} }; yona.http = { ajax: () => Promise.resolve({}), get: () => { gets++; return new Promise((r) => waiting.push(r)); } }; new yona.issue.View({ urls: {} });
      const tick = () => new Promise((x) => setTimeout(x, 10)); for (let i = 0; i < 3; i++) { $('select').trigger('change'); await tick(); } const during = gets; waiting.shift()(''); await tick(); const after = gets; waiting.shift()(''); await tick(); return [during, after, gets];
    });
    assert.deepEqual(n, [1, 2, 2]); await done(page);
  } },
  { name: '변경 알림: 댓글이 줄면 기준을 낮춰 다음 새 댓글을 알리고, 문구는 메시지 키에서 읽는다', async run() {
    const page = await open('<input id="numOfComments" value="5"><input id="issueBodyChecksum" value="a">', ['esm/service/detectChange.js']);
    const notes = await page.evaluate(async () => {
      const real = window.setTimeout; const queue = []; window.setTimeout = (f) => { queue.push(f); return 0; }; yona.ui = { Favicon: function () { this.badge = () => {}; } }; const answers = [{ numOfComments: 4 }, { numOfComments: 5, commentAuthorName: '<b>' }, { numOfComments: 7 }, { numOfComments: 7, issueBodyChanged: true }]; const bases = []; yona.http.ajax = (o) => { bases.push(Number(JSON.parse(o.data).numOfComments)); return Promise.resolve(answers.shift()); };
      detectPageChange('/x'); for (let i = 0; i < 4; i++) { queue.shift()(); await new Promise((x) => real(x, 5)); } return { bases, titles: window.__notes.map((n) => n[0]), link: $('<p>').html(window.__notes[0][1]).text() };
    });
    assert.deepEqual(notes, { bases: [5, 4, 5, 7], titles: ['issue.changed.newComment|&lt;b&gt;', 'issue.changed.newComments', 'issue.changed.updated'], link: 'issue.changed.reload' }); await done(page);
  } },
  { name: '이동 단추(Elevator)의 설명은 메시지 키에서 읽는다', async run() {
    const page = await open('', ['esm/ui/Elevator.js']); const r = await page.evaluate(() => { yona.ui.Elevator.init({ tooltips: true }); return $('.jq-title').map((i, e) => e.textContent).get(); }); assert.deepEqual(r, ['common.moveToTop', 'common.moveToBottom']); await done(page);
  } },
  { name: '글 저장: 제출하면 기다리던 초안 타이머를 취소한다. 검사에 걸린 마일스톤은 초안을 남긴다(이슈, 게시글, 마일스톤)', async run() {
    for (const [file, name, html, options] of [['issue.Write', 'issue.Write', '<form id="f"><input id="title"><textarea id="body"></textarea><input id="issueDueDate"></form>', {}], ['board.Write', 'board.Write', '<form id="f"><input id="title"><textarea id="body"></textarea></form>', {}], ['milestone.Write', 'milestone.Write', '<form id="milestone-form"><input id="title"><textarea id="body" data-editor-mode="content-body"></textarea><input id="due" value="abc2026-12-28"></form>', { elDueDate: '#due' }]]) {
      const page = await open(html, [`esm/service/temporarySaveHandler.js`, `esm/service/${file}.js`], 'const store = new Map(); Object.defineProperty(window, "localStorage", { value: { getItem: (k) => store.has(k) ? store.get(k) : null, setItem: (k, v) => store.set(k, String(v)), removeItem: (k) => store.delete(k), key: (i) => [...store.keys()][i] || null, get length() { return store.size; } } }); yona.ui = { Dropdown: function () {} };');
      await page.clock.install();
      await page.evaluate(([n, o]) => { new (n.split('.').reduce((a, k) => a[k], yona))(o); $('#title').val('제목'); $('#body').val('쓰던 글').trigger('keyup'); HTMLFormElement.prototype.submit = () => {}; }, [name, options]);
      const draft = () => page.evaluate(() => localStorage.getItem(location.pathname));
      if (file === 'milestone.Write') { await page.clock.runFor(6000); await page.evaluate(() => { $('#milestone-form').trigger('submit'); }); assert.deepEqual(await page.evaluate(() => window.__notes), ['milestone.error.duedateFormat'], '앞에 글자가 붙은 날짜는 거절한다'); assert.equal(await draft(), '쓰던 글', '막힌 제출은 초안을 남긴다'); await page.evaluate(() => { $('#due').val('2026-12-28'); $('#body').val('더 쓴 글').trigger('keyup'); }); }
      await page.evaluate(() => { $('form').trigger('submit'); }); await page.clock.runFor(6000); assert.equal(await draft(), null, `${file}: 제출한 글의 초안이 되살아났다`); await done(page);
    }
  } },
  { name: '단축키: 기본 선택 상자와 편집할 수 있는 요소에서 친 글자는 단축키가 아니다', async run() {
    const page = await open('<select id="s"><option>a</option></select><div id="e" contenteditable="true"><b id="b">x</b></div><div id="d" tabindex="0">y</div>', ['esm/ShortcutKey.js']);
    await page.evaluate(() => { window.__hits = []; yona.ShortcutKey.attach('I', (info) => window.__hits.push(info.bFormInput)); });
    for (const id of ['#s', '#e', '#d']) { await page.focus(id); await page.keyboard.press('i'); } assert.deepEqual(await page.evaluate(() => window.__hits), [true, true, false]); await done(page);
  } },
  { name: '알림 설정: 화면을 다시 열어도 문서에 건 탭 처리기는 하나이다', async run() {
    const page = await open('<h4 id="notification-project-title"></h4><ul id="notification-projects"><li><a>가</a></li></ul>', ['esm/service/user.NotificationProjects.js']);
    const n = await page.evaluate(() => { for (let i = 0; i < 3; i++) new yona.user.NotificationProjects(); const events = $._data(document, 'events') || {}; return (events['shown'] || []).length; }); assert.equal(n, 1); await done(page);
  } },
  { name: '파비콘 배지: 다른 출처의 아이콘이면 아이콘 없이 배지만 그린다', async run() {
    const page = await open('', [], 'document.head.insertAdjacentHTML("beforeend", \'<link rel="icon" href="http://cdn.test/i.png">\');');
    await page.route('http://cdn.test/**', (r) => r.fulfill({ contentType: 'image/png', body: Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==', 'base64') }));
    await page.addScriptTag({ content: classicFromEsm('esm/ui/Favicon.js') }); await page.evaluate(() => { new yona.ui.Favicon({}).badge('N'); }); await page.waitForTimeout(300);
    assert.match(await page.evaluate(() => document.querySelector('link[rel=icon]').getAttribute('href')), /^data:image\/png/); await done(page);
  } },
  { name: '모듈: 등록되지 않은 이름은 없는 주소를 불러오지 않고 콘솔 오류로 알린다', async run() {
    const page = await open('', []); const logged = []; page.on('console', (m) => { if (m.type() === 'error') logged.push(m.text()); }); const requested = []; page.on('request', (r) => requested.push(r.url()));
    const r = await page.evaluate(() => { window.__cb = 0; const result = $yona.loadModule('no.Such', {}, () => window.__cb++); return [result, document.querySelectorAll('script[src]').length, window.__cb]; }); await page.waitForTimeout(50);
    assert.deepEqual(r, [false, 0, 0]); assert.equal(requested.length, 0); assert.ok(logged.some((t) => t.includes('no.Such')), logged.join()); await done(page);
  } },
  { name: '메일 보내기와 역할 변경은 받은 주소와 응답을 콘솔에 남기지 않고, 게시판의 라벨 고르기도 콘솔에 찍지 않는다', async run() {
    const page = await open('<div class="mess-mail-wrap"><input type="radio" name="mailingType" value="all" checked><button id="write-email"></button></div><div class="members"><button data-action="apply" data-href="/r" data-loginId="kim"></button><input name="roleof-kim" value="1"></div><form id="option_form"><select data-search="labelIds" multiple><option value="3"></option></select></form><div class="post-list-wrap"><a data-label-id="3" data-category-id="1"></a></div>',
      ['esm/service/site.MassMail.js', 'esm/service/organization.Member.js', 'esm/service/board.List.js'], 'yona.ui = { Typeahead: function () {} }; yona.Pagination = { update() {} }; window._initTwoColumnMode = () => {}; HTMLFormElement.prototype.submit = () => {}; $yona.sendForm = (o) => o.fOnLoad(["secret@example.com"], "success", { responseText: "" });');
    const logged = []; page.on('console', (m) => logged.push(m.text()));
    const v = await page.evaluate(() => { new yona.site.MassMail({}); new yona.organization.Member({}); new yona.board.List({}); $('#write-email').trigger('click'); $('[data-action=apply]').trigger('click'); $('.post-list-wrap a').trigger('click'); return $('[data-search]').val(); }); await page.waitForTimeout(30);
    assert.deepEqual(v, ['3']); assert.deepEqual(logged, []); await done(page);
  } },
  { name: '하위 경로 배포: 서버의 JSON이 준 그림과 첨부 주소에 접두어를 한 번만 붙이고 외부 주소는 그대로 둔다', async run() {
    const page = await pageWith({ html: '<select id="s"></select><div id="c"><ul class="attached-files"></ul><textarea id="t"></textarea></div>', scripts: [{ content: FAKE_XHR }, { content: 'window.yonaContextPath = "/yona"; $yona.formatFileSize = String;' }, 'lib/select2/select2.js', 'esm/ui/Select2.js', 'esm/Files.js', 'esm/Attachments.js', 'esm/service/organization.Member.js', 'esm/service/project.Member.js', 'esm/service/code.Browser.js'] });
    const r = await page.evaluate(() => {
      const urls = ['/files/1', '/yona/files/1', 'https://g.test/a?s=1', '//cdn.test/a', '']; const users = urls.map((avatarUrl, i) => ({ loginId: 'u' + i, name: 'n', avatarUrl }));
      const found = yona.ui.Select2.userSearch('/x').processResults(users).results.map((u) => u.avatarUrl); yona.ui.Select2.selectUsers('#s', users); const chosen = $('#s option').map((i, e) => e.dataset.avatarUrl).get();
      yona.Files.init({ sUploadURL: '/up' }); new yona.Attachments({ elContainer: $('#c')[0], elTextarea: $('#t')[0], sUploaderId: 'ns', sTplFileItem: '<li class="attached-file" data-href="{{fileHref}}"><div class="progress"><div class="bar"></div></div></li>' }); yona.Files.attach('beforeUpload', (d) => { $('#t').val('<!--_' + d.oFile.nSubmitId + '_-->'); }, 'ns');
      yona.Files.uploadFile(new File(['x'], 'a.png'), 'ns'); window.__xhrs[0].finish(200, 'OK', 'application/json', JSON.stringify({ id: 3, name: 'a.png', url: '/files/3', mimeType: 'image/png', size: 1 }));
      const renders = []; yona.ui.Typeahead = function (s, o) { renders.push(o.htData.render); }; new yona.organization.Member({}); new yona.project.Member({}); const info = "<img class='mention_image' src='/files/1'><b class='mention_name'>a &lt;b&gt;</b>";
      return { found, chosen, text: $('#t').val().trim(), info: renders.map((f) => { const d = document.createElement('div'); d.innerHTML = f(info); return [d.querySelector('img').getAttribute('src'), d.textContent]; }) };
    });
    const expected = ['/yona/files/1', '/yona/files/1', 'https://g.test/a?s=1', '//cdn.test/a', ''];
    assert.deepEqual(r, { found: expected, chosen: expected, text: '![a.png](/yona/files/3)', info: [['/yona/files/1', 'a <b>'], ['/yona/files/1', 'a <b>']] }); await done(page);
  } },
  { name: '이슈 링크: 올바른 UTF-8이 아닌 퍼센트 인코딩이 있어도 그 뒤의 화면 초기화가 이어지고 툴팁에는 원래 주소가 보인다', async run() {
    const code = templateSnippet('common/scripts.html', '    function initContent(root)', '</script>');
    const page = await open('<div class="markdown-wrap"><a class="issueLink" href="/o/p/issue/1?a=%E0">x</a><a class="issueLink" href="/o/p/issue/2?a=%ED%95%9C">y</a><a class="out" href="https://out.test/">z</a></div>', [{ content: 'window.__tips = []; window.tippy = (el, o) => window.__tips.push(o.content); window.autosize = () => {}; yona.OriginalMessage = { hide() {} };' }, { content: code }]);
    const r = await page.evaluate(() => { let error = null; try { initContent(document); } catch (e) { error = e.message; } return [error, window.__tips, $('.out').attr('target')]; });
    assert.deepEqual(r, [null, ['/o/p/issue/1?a=%E0', '/o/p/issue/2?a=한'], '_blank']); await done(page);
  } },
  { name: '제목 머리말: 작은따옴표가 든 머리말에 마우스를 올리거나 눌러도 같은 머리말을 찾는다(이슈 목록, 게시판, 마일스톤)', async run() {
    const rows = '<li class="post-item" data-value="[Bob\'s] a"><span class="title-prefix">[Bob\'s]</span></li><li class="post-item" data-value="[b]"><span class="title-prefix">[b]</span></li><li class="post-item" data-value="[Bob\'s] c"><span class="title-prefix">[Bob\'s]</span></li><input class="textbox">';
    for (const [file, from] of [['issue/list.html', '    var $titlePrefix'], ['board/list.html', '        var $titlePrefix']]) {
      const page = await open(rows, [{ content: '(function () {' + templateSnippet(file, from, '  });\n</script>').replace(/\}\);\s*$/, '});') + '})();' }]);
      const n = await page.evaluate(() => { $('.title-prefix').first().trigger('mouseover'); return $('.title-prefix-hover').length; }); assert.equal(n, 2, file); await done(page);
    }
    const page = await open(rows, [{ content: templateSnippet('milestone/view.html', '        $(".title-prefix").on(', '        $yona.loadModule') }]);
    const shown = await page.evaluate(() => { $('.title-prefix').first().trigger('click'); return $('.post-item').filter((i, e) => e.style.display !== 'none').length; }); assert.equal(shown, 2); await done(page);
  } },
  { name: '나를 부른 댓글: 이름에 작은따옴표나 역슬래시가 있어도 그 댓글과 링크를 강조하고, 이름이 없으면 아무것도 강조하지 않는다', async run() {
    for (const file of ['issue/view.html', 'board/view.html', 'pullrequest/view.html']) {
      for (const [name, expected] of [["O'Brien\\", 1], ['', 0]]) {
        const code = templateSnippet(file, '        // detect comment which contains mention at me', file.startsWith('pull') ? '    });\n</script>' : (file.startsWith('issue') ? "        $root.find('.comment-translate')" : "        $('#translate')"));
        const js = code.replace(/\/\*\[\[\$\{currentUser\.pureName\}\]\]\*\/ ""/g, () => JSON.stringify(name)).replace(/\[\(\$\{helper\.escape\(currentUser\.pureName\)\}\)\]/g, () => name.replace("'", '&#x27;'));
        const page = await open('<ul><li class="comment"><div class="comment-body"></div></li><li class="comment"><div class="comment-body">다른 사람</div></li></ul>', []);
        const r = await page.evaluate(([js, name]) => { document.querySelector('.comment-body').textContent = '@' + (name || '누구') + ' 확인'; let error = null; try { new Function('$root', js)($(document)); } catch (e) { error = e.message; } return [error, $('.mentioned').length]; }, [js, name]);
        assert.deepEqual(r, [null, expected], `${file} ${name}`); await done(page);
      }
    }
  } },
];

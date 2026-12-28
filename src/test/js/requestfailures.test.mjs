// 화면 스크립트가 요청에 실패했을 때 사용자에게 알리고 화면을 서버의 상태와 맞추는지 확인한다.
// 연결이 끊긴 응답, JSON이 아닌 200 응답, 권한이 사라진 요청처럼 평소에는 보기 어려운 경우를 가짜 응답으로 만든다.
import assert from 'node:assert/strict';
import { pageWith, FAKE_XHR } from './harness.mjs';

/** 인자까지 보이는 문구 함수와 알림 기록이다. */
const MESSAGES = { content: 'window.Messages = function (k) { return [].slice.call(arguments).join("|"); }; window.__notes = [];' };
const NOTES = { content: '$yona.notify = function (m) { window.__notes.push(m); }; $yona.alert = $yona.showAlert = $yona.notify;' };
const real = ['lib/mustache.js', MESSAGES, 'common/yona.Common.js', NOTES];
const notes = (page) => page.evaluate(() => window.__notes);
/** 머리는 200으로 받았지만 본문을 읽다가 연결이 끊긴 응답이다. */
const BROKEN_BODY = { content: 'window.fetch = function () { return Promise.resolve({ ok: true, status: 200, statusText: "OK", headers: new Headers(), text: function () { return Promise.reject(new TypeError("network error")); } }); };' };

export const tests = [
  { name: 'yona.http: 본문을 읽다 끊기면 네트워크 오류와 같은 응답 객체로 거절한다', async run() {
    const page = await pageWith({ scripts: [BROKEN_BODY] });
    const r = await page.evaluate(async () => {
      const out = {}; try { await yona.http.get('/x'); } catch (f) { out.awaited = f && [f.status, f.readyState]; }
      await new Promise((resolve) => { yona.http.ajax('/x', { error: (xhr, status) => { out.error = [xhr && xhr.status, status]; resolve(); } }); }); return out;
    });
    await page.close(); assert.deepEqual(r, { awaited: [0, 0], error: [0, 'error'] });
  } },
  { name: '$yona.sendForm: 본문을 읽다 끊기면 실패 처리기를 한 번 부른다', async run() {
    const page = await pageWith({ stubs: false, scripts: [...real, BROKEN_BODY] });
    const r = await page.evaluate(async () => { const out = []; $yona.sendForm({ sURL: '/x', fOnLoad: () => out.push('load'), fOnError: (xhr, status) => out.push([xhr.status, status]) }); await new Promise((x) => setTimeout(x, 30)); return out; });
    assert.deepEqual(page.errors, []); await page.close(); assert.deepEqual(r, [[0, 'error']]);
  } },
  { name: '파일 올리기: 200으로 HTML이나 모양이 다른 JSON을 받으면 상태가 든 오류를 넘긴다', async run() {
    const page = await pageWith({ scripts: [{ content: FAKE_XHR }, { content: '$yona.formatFileSize = String;' }, 'esm/Files.js'] });
    const r = await page.evaluate(() => {
      const seen = []; yona.Files.init({ sUploadURL: '/up' }); yona.Files.attach({ errorUpload: (d) => seen.push([d.oRes.status, d.oRes.statusText]), successUpload: () => seen.push('success') }, 'ns');
      [['text/html', '<html>로그인</html>'], ['application/json', '{"id":1}'], ['application/json', 'null']].forEach(([type, body], i) => { yona.Files.uploadFile(new File(['x'], 'a'), 'ns'); window.__xhrs[i].finish(200, 'OK', type, body); });
      return seen;
    });
    assert.deepEqual(page.errors, []); await page.close(); assert.deepEqual(r, [[200, 'parsererror'], [200, 'parsererror'], [200, 'parsererror']]);
  } },
  { name: '마크다운 미리보기: 실패하면 알리고, 늦게 온 앞 요청의 응답은 버린다', async run() {
    const page = await pageWith({ html: '<div id="p"></div>', stubs: false, scripts: [...real, 'esm/Markdown.js'] });
    const r = await page.evaluate(() => {
      const sent = []; yona.http.ajax = (u, o) => { sent.push(o); }; yona.Markdown.init({ sMarkdownRendererUrl: '/md' }); const p = $('#p');
      yona.Markdown.render(p, 'a'); yona.Markdown.render(p, 'b'); sent[1].success('<p>B</p>'); sent[0].success('<p>A</p>'); const html = p.html();
      yona.Markdown.render(p, 'c'); yona.Markdown.render(p, 'd'); sent[2].error({ status: 500, statusText: 'X' }); const stale = window.__notes.length; sent[3].error({ status: 403, statusText: 'Forbidden' }); return { html, stale };
    });
    const n = await notes(page); await page.close(); assert.deepEqual(r, { html: '<p>B</p>', stale: 0 }); assert.deepEqual(n, ['error.failedTo|common.editor.preview|403|Forbidden']);
  } },
  { name: '이슈 보기: 상태 바꾸기, 관심, 댓글 추천이 실패하면 알린다. 서버가 준 HTML은 알림에 넣지 않는다', async run() {
    const page = await pageWith({ stubs: false, html: '<button id="watch-button">w</button><div id="timeline"><button class="vote" data-request-type="comment-vote" data-request-uri="/v">v</button></div><form id="comment-form"><textarea data-editor-mode="comment-body"></textarea></form><button id="dynamic-comment-btn"></button>',
      scripts: [...real, { content: 'yona.Files = { getUploader() { return null; } }; yona.Attachments = function () {}; window.__unhandled = 0; window.addEventListener("unhandledrejection", () => window.__unhandled++); window.fetch = () => Promise.resolve(new Response("<html><h1>오류 화면</h1></html>", { status: 403, statusText: "Forbidden" }));' }, 'esm/service/issue.View.js'] });
    await page.evaluate(async () => { new yona.issue.View({ issueId: 1, nextState: 'closed', urls: { watch: '/w', unwatch: '/u', nextState: '/n', timeline: '/t' } }); for (const s of ['#dynamic-comment-btn', '#watch-button', '.vote']) { $(s).trigger('click'); await new Promise((x) => setTimeout(x, 30)); } });
    const n = await notes(page); assert.equal(await page.evaluate(() => window.__unhandled), 0); await page.close();
    assert.deepEqual(n, ['error.failedTo|button.nextState.closed|403|Forbidden', 'error.failedTo|issue.watch|403|Forbidden', 'error.failedTo|common.comment.vote|403|Forbidden']);
  } },
  { name: '관심 단추: 게시글, 풀 리퀘스트, 커밋(Git과 Subversion), 프로젝트에서 실패하면 알린다', async run() {
    const cases = [['esm/service/board.View.js', 'yona.board.View', 'post.watch'], ['esm/service/git.View.js', 'yona.git.View', 'project.watch'], ['esm/service/code.SvnDiff.js', 'yona.code.SvnDiff', 'notification.watch'], ['esm/service/code.Diff.js', 'yona.code.Diff', 'notification.watch'], ['esm/service/project.Global.js', 'yona.project.Global', 'project.watch']];
    for (const [file, name, title] of cases) {
      const page = await pageWith({ stubs: false, html: '<div class="diff-wrap"><div id="commit"></div><div class="diff-body"></div></div><a href="#x" class="watchBtn" id="watch-button">w</a>', scripts: [...real, { content: 'yona.Files = { getUploader() { return null; } }; yona.Attachments = function () {}; yona.CodeCommentThread = { init() {} }; window.fetch = () => Promise.resolve(new Response("", { status: 403, statusText: "Forbidden" }));' }, file] });
      await page.evaluate(async (name) => { new (name.split('.').reduce((o, k) => o[k], window))({ sWatchUrl: '/w', sUnwatchUrl: '/u', sCodeURL: '/c' }); $('#watch-button').trigger('click'); await new Promise((x) => setTimeout(x, 40)); }, name);
      const n = await notes(page); await page.close(); assert.deepEqual(n, [`error.failedTo|${title}|403|Forbidden`], file);
    }
  } },
  { name: '구성원 후보: 괄호와 대괄호가 든 검색어를 이어 쳐도 오류가 없고, 조회에 실패하면 빈 목록으로 끝낸다(조직, 프로젝트, 공통 자동 완성)', async run() {
    for (const [file, start] of [['esm/service/organization.Member.js', 'organization.Member'], ['esm/service/project.Member.js', 'project.Member'], ['esm/ui/Typeahead.js', null]]) {
      const page = await pageWith({ stubs: false, html: '<input id="loginId">', scripts: [...real, 'esm/ui/Typeahead.js'] });
      const r = await page.evaluate(() => { window.__sent = []; $yona.sendForm = (o) => { window.__sent.push(o.htData.query); if (window.__fail) { if (o.fOnError) o.fOnError({ status: 500 }); return; } o.fOnLoad([], 'success', { getResponseHeader: () => null }); }; });
      if (start) await page.addScriptTag({ content: (await import('./harness.mjs')).classicFromEsm(file) });
      const out = await page.evaluate((start) => {
        let source; const Real = yona.ui.Typeahead;
        if (start) { yona.ui.Typeahead = function (el, o) { source = o.htData.source; }; new (start.split('.').reduce((o, k) => o[k], yona))({ sActionURL: '/users' }); }
        else { const input = document.getElementById('loginId'); new Real('#loginId', { sActionURL: '/users' }); source = (q, done) => { input.value = q; input.dispatchEvent(new Event('input', { bubbles: true })); input.dispatchEvent(new KeyboardEvent('keyup', { key: 'a', bubbles: true })); done([]); }; }
        const lists = []; const errors = []; const ask = (q) => { try { source(q, (l) => lists.push(l)); } catch (e) { errors.push(e.message); } };
        ask('('); ask('(a'); ask('[b'); window.__fail = true; window.__before = lists.length; ask('zz'); return { errors, last: lists.length - window.__before, sent: window.__sent };
      }, start);
      const errors = page.errors; await page.close(); assert.deepEqual([out.errors, errors], [[], []], file); assert.equal(out.last, 1, file); if (start) assert.deepEqual(out.sent, ['(', '[b', 'zz'], file);
    }
  } },
];

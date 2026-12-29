import assert from 'node:assert/strict';
import { pageWith, templateSnippet } from './harness.mjs';

/** 번역 버튼 핸들러 조각을 실행하고, 버튼을 눌렀을 때 버튼이 비활성화되는지 본다. */
async function translateDisables(template, from, to, buttonHtml, selector) {
  // 이슈 보기는 바뀐 영역(`$root`) 안에서 찾는다. 여기서는 문서 전체이다
  const snippet = 'var $root = $(document);' + templateSnippet(template, from, to);
  const page = await pageWith({ html: buttonHtml + '<div class="markdown-wrap"></div><div id="comment-body-9"><div class="markdown-wrap"></div></div>' });
  const disabled = await page.evaluate(async ([code, sel]) => {
    // jQuery는 성공 콜백의 `this`를 요청 설정 객체로 준다. 버튼이 아니다
    ((window.yona = window.yona || {}).http = (window.yona.http || {})).ajax = function () { return $.Deferred().resolveWith({ url: '/translation' }, [{ translated: '번역' }]).promise(); };
    new Function(code)();
    $(sel).trigger('click');
    await new Promise((r) => setTimeout(r, 10));
    return $(sel).attr('disabled') === 'disabled';
  }, [snippet, selector]);
  await page.close();
  return disabled;
}

/** 번역에 실패하면 알리고, 다시 누르면 다시 요청하는지 본다. 요청 수와 알림을 돌려준다. */
async function translateFails(template, from, to, buttonHtml, selector, status) {
  const page = await pageWith({ html: buttonHtml + '<div class="markdown-wrap"></div>' });
  const out = await page.evaluate(async ([code, sel, status]) => {
    let sent = 0; const alerts = []; window.Messages = (k) => k; window.$yona = { ...(window.$yona || {}), alert: (m) => alerts.push(m) };
    ((window.yona = window.yona || {}).http = (window.yona.http || {})).ajax = function () { sent++; return $.Deferred().reject({ status }).promise(); };
    new Function(code)();
    for (let i = 0; i < 2; i++) { $(sel).trigger('click'); await new Promise((r) => setTimeout(r, 10)); }
    return [sent, alerts];
  }, ['var $root = $(document);' + templateSnippet(template, from, to), selector, status]);
  await page.close();
  return out;
}
const TRANSLATE = [
  ['board/view.html', "$('#translate').", "$('.comment-translate').", '<button id="translate"></button>', '#translate'],
  ['board/view.html', "$('.comment-translate').", 'yona.ui.Elevator.init', '<button class="comment-translate" data-comment-id="9"></button>', '.comment-translate'],
  ['issue/view.html', "$('#translate').", '// 이메일 복사 단추', '<button id="translate"></button>', '#translate'],
  ['issue/view.html', "$root.find('.comment-translate').", '$root.find(".editorSeries")', '<button class="comment-translate" data-comment-id="9"></button>', '.comment-translate']
];

export const tests = [
  { name: '번역하지 못하면 까닭을 알리고 다시 누를 수 있다', async run() {
    for (const c of TRANSLATE) for (const [status, key] of [[502, 'error.internalServerError'], [403, 'error.forbidden'], [404, 'error.notfound']]) assert.deepEqual(await translateFails(...c, status), [2, [key, key]], c[0] + ' ' + c[4]);
  } },
  { name: '알림의 더 보기는 받지 못하면 까닭을 알리고 단추를 남긴다', async run() {
    const code = templateSnippet('index/partial-notifications.html', '$(document).ready(function(){', '</script>').replace(/\[\[@\{\/notification\}\]\]/, '"/notification"').replace(/\[\([^\]]*\)\]/g, '20');
    const page = await pageWith({ html: '<ul class="activity-streams"></ul><a id="notification-more">더 보기</a>' });
    const out = await page.evaluate(async (code) => {
      const alerts = []; let answer = null; window.Messages = (k) => k; window.$yona = { ...(window.$yona || {}), alert: (m) => alerts.push(m) };
      yona.http.get = (url, done) => { const d = $.Deferred(); if (done) d.done(done); if (answer === null) d.reject({ status: 0 }); else d.resolve(answer); return d.promise(); };
      new Function(code)(); await new Promise((r) => $(r)); const wait = () => new Promise((r) => setTimeout(r, 10));
      $('#notification-more').trigger('click'); await wait(); const kept = $('#notification-more').length;
      answer = '<li class="n">하나</li>'; $('#notification-more').trigger('click'); await wait();
      return [alerts, kept, $('#notification-more').length, $('.activity-streams .n').length];
    }, code);
    assert.deepEqual(out, [['error.internalServerError'], 1, 0, 1]); await page.close();
  } },
  { name: '사용 현황은 하위 경로에 올린 서버에서도 화면 종류를 바르게 센다', async run() {
    const code = templateSnippet('common/analytics.html', 'var RESERVED', 'var measurementId') + templateSnippet('common/analytics.html', 'function twoColumnScreen', 'var twoColumn = ');
    const page = await pageWith({});
    const out = await page.evaluate((code) => ['""', '"/yona/"'].map((context) => new Function(code.replace('[[@{/}]]', context) + `
      return ['/user/issues', '/organizations/a/issues', '/o/p/issues', '/o'].map((p) => { const path = (${context} || '/').replace(/\\/$/, '') + p; return [maskPath(path), twoColumnScreen(path)]; });`)()), code);
    const expected = [['/user', 'my_issues'], ['/organizations', 'org_issues'], ['/:owner/:project/issues', 'project_issues'], ['/:owner', 'user_profile']];
    assert.deepEqual(out, [expected, expected]); await page.close();
  } },
  { name: 'data-confirm 폼은 문구를 그대로 물어 취소하면 보내지 않고 다른 제출 처리기도 부르지 않는다', async run() {
    const snippet = templateSnippet('common/scripts.html', 'document.addEventListener("submit"', '</script>');
    const page = await pageWith({ html: `<form id="f"><button>b</button></form><form id="g"><button>c</button></form>` });
    const out = await page.evaluate((code) => {
      const log = []; let answer = false;
      window.confirm = (m) => { log.push(m); return answer; };
      new Function(code)();
      document.addEventListener('submit', (e) => { log.push('제출 ' + e.target.id); e.preventDefault(); });
      document.getElementById('f').setAttribute('data-confirm', `'비밀번호 찾기'로 "먼저" \\ 정하십시오`);
      const click = (id) => document.querySelector(`#${id} button`).click();
      click('f'); answer = true; click('f'); click('g');
      return log;
    }, snippet);
    const message = `'비밀번호 찾기'로 "먼저" \\ 정하십시오`;
    assert.deepEqual(out, [message, message, '제출 f', '제출 g']); assert.deepEqual(page.errors, []); await page.close();
  } },
  { name: '감사 사슬의 끝을 다시 만든 적이 있으면 온전하다는 결과와 함께 경고한다', async run() {
    const snippet = templateSnippet('audit/list.html', '(function () {', '</script>');
    const html = '<button class="audit-verify" data-url="/verify"></button><div class="audit-verify-result" data-ok="온전 {0}" data-broken="깨짐 {0} {1}" data-rebuilt="다시 만듦 {0}" data-failed="실패"></div>';
    const page = await pageWith({ html });
    const out = await page.evaluate(async (code) => {
      let answer; window.fetch = async () => ({ ok: true, json: async () => answer });
      new Function(code)();
      const verify = async (v) => {
        answer = v; document.querySelector('.audit-verify').click(); await new Promise((r) => setTimeout(r, 10));
        const box = document.querySelector('.audit-verify-result'); return [box.textContent, box.classList.contains('text-success'), box.classList.contains('text-danger')];
      };
      return [await verify({ ok: true, checked: 3, rebuiltId: null }), await verify({ ok: true, checked: 3, rebuiltId: 2 }), await verify({ ok: false, checked: 1, brokenId: 2, reason: 'hash', rebuiltId: null })];
    }, snippet);
    assert.deepEqual(out, [['온전 3', true, false], ['온전 3 다시 만듦 2', false, false], ['깨짐 2 hash', false, true]]); assert.deepEqual(page.errors, []); await page.close();
  } },
  { name: '글 번역 단추는 번역을 받은 뒤 비활성화된다 (C064, 게시판)', async run() {
    assert.equal(await translateDisables('board/view.html', "$('#translate').on(", 'yona.ui.Elevator.init', '<button id="translate"></button>', '#translate'), true);
  } },
  { name: '댓글 번역 단추는 번역을 받은 뒤 비활성화된다 (C064, 게시판)', async run() {
    assert.equal(await translateDisables('board/view.html', "$('.comment-translate').on(", 'yona.ui.Elevator.init', '<button class="comment-translate" data-comment-id="9"></button>', '.comment-translate'), true);
  } },
  { name: '글 번역 단추는 번역을 받은 뒤 비활성화된다 (C064, 이슈)', async run() {
    assert.equal(await translateDisables('issue/view.html', "$('#translate').on(", '// 이메일 복사 단추', '<button id="translate"></button>', '#translate'), true);
  } },
  { name: '댓글 번역 단추는 번역을 받은 뒤 비활성화된다 (C064, 이슈)', async run() {
    assert.equal(await translateDisables('issue/view.html', "$root.find('.comment-translate').on(", '$root.find(".editorSeries")', '<button class="comment-translate" data-comment-id="9"></button>', '.comment-translate'), true);
  } },
  { name: '게시판 라벨을 고르면 jQuery 3에 없는 .error 때문에 오류가 나지 않는다 (R-30)', async run() {
    const snippet = templateSnippet('board/view.html', "var $boardLabels", '// detect comment');
    const page = await pageWith({ html: '<div class="board-labels"><select><option>a</option></select></div>' });
    const out = await page.evaluate(async (code) => {
      ((window.yona = window.yona || {}).http = (window.yona.http || {})).ajax = function () { return $.Deferred().resolve({}).promise(); };
      new Function(code)();
      var e = $.Event('change'); e.val = [1];
      try { $('.board-labels select').trigger(e); } catch (err) { return err.message; }
      return 'ok';
    }, snippet);
    await page.close();
    assert.equal(out, 'ok', out);
  } },
  { name: '알림의 링크나 이미지를 눌러도 더 보기가 접히거나 펴지지 않는다 (C077)', async run() {
    const snippet = templateSnippet('index/notifications.html', "$('.notification-wrap').on('click','[data-toggle=\"learnmore\"]'", 'function checkOverflow');
    const html = '<div class="notification-wrap"><div id="n" data-toggle="learnmore" data-target="m1"><span class="text">본문</span><a href="#x">링크</a><div class="more">...</div></div></div><div id="m1"><div class="message"></div></div>';
    const page = await pageWith({ html });
    const out = await page.evaluate((code) => {
      new Function(code)();
      var shown = function () { return $('.more').css('display') !== 'none'; };
      $('#n a')[0].dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true }));
      var afterLink = shown();
      $('#n .text')[0].dispatchEvent(new MouseEvent('click', { bubbles: true }));
      return { afterLink: afterLink, afterText: shown() };
    }, snippet);
    await page.close();
    assert.equal(out.afterLink, true, '링크를 눌렀는데 더 보기가 토글되었다');
    assert.equal(out.afterText, false, '본문을 누르면 토글되어야 한다');
  } },
  { name: '홈의 안내(버튼 영역)는 처음에 접혀 있고, 펼친 상태를 기억해 다음에도 펼친다 (A-493)', async run() {
    const snippet = templateSnippet('index/notifications.html', '// 접기 단추의 힌트(title)', "$('.notification-wrap').on('click','[data-toggle=\"learnmore\"]'");
    const html = '<div class="site-guide-outer hide">안내</div><div class="guide-toggle"><button id="toggleIntro"></button></div>';
    const run = async (stored, click) => {
      const page = await pageWith({ html });
      const out = await page.evaluate(([code, st, doClick]) => {
        const m = new Map(st === null ? [] : [['yobi-intro', st]]);
        Object.defineProperty(window, 'localStorage', { configurable: true, value: { getItem: (k) => (m.has(k) ? m.get(k) : null), setItem: (k, v) => m.set(k, String(v)) } });
        new Function(code)();
        if (doClick) document.getElementById('toggleIntro').dispatchEvent(new MouseEvent('click', { bubbles: true }));
        return { hidden: document.querySelector('.site-guide-outer').classList.contains('hide'), stored: m.get('yobi-intro') };
      }, [snippet, stored, click]);
      await page.close();
      return out;
    };
    assert.equal((await run(null, false)).hidden, true, '기억한 값이 없으면 접힌 채로 시작한다');
    assert.equal((await run('false', false)).hidden, true, '접어 둔 상태는 접힌 채로');
    assert.equal((await run('true', false)).hidden, false, '펼쳐 둔 상태는 펼친 채로');
    const opened = await run(null, true);
    assert.equal(opened.hidden, false, '단추를 누르면 펼쳐진다');
    assert.equal(opened.stored, 'true', '펼침을 기억한다');
  } },
];

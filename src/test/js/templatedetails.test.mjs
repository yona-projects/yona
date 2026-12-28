// 화면 템플릿에 든 스크립트와 속성이 드문 경우(요청 실패, 화면을 떠나는 동작)에도 바르게 동작하는지 확인한다.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { pageWith, templateSnippet, ROOT } from './harness.mjs';

const TEMPLATES = path.join(ROOT, 'src/main/resources/templates');
const files = fs.readdirSync(TEMPLATES, { recursive: true }).filter((f) => f.endsWith('.html'));
/** 인라인 표현 `[(...)]`를 글자로 바꿔 그대로 실행할 수 있게 한다. */
const inline = (code) => code.replace(/\[\(\$\{[^\n]*?\}\)\]/g, 'x');
/** 응답을 정해 두는 가짜 `fetch`이다. 보낸 요청은 `__sent`에 쌓인다. */
const reply = (status, type, body) => ({ content: `window.__sent = []; window.fetch = function (u, o) { __sent.push([o.method, u]); return Promise.resolve(new Response(${JSON.stringify(body)}, { status: ${status}, headers: { 'Content-Type': '${type}' } })); };` });
const settle = (page) => page.waitForTimeout(60);

const USERS = `<ul class="user-list-wrap"><li><button data-toggle="reset-password" data-href="/reset" data-login-id="kim">r</button><button data-toggle="account-delete" data-href="/del" data-user-id="kim" data-user-name="&lt;img src=x onerror=window.__pwned=1&gt;">d</button></li></ul>
<div id="alertDeletionWrap"><span id="userInfo"></span><button id="accountToggleBtn">예</button></div>
<div id="resetPasswordConfirm"><span id="resetPasswordTarget"></span><button id="resetPasswordGo">예</button></div><div id="resetPasswordResult"><span id="resetPasswordResultTarget"></span><code id="resetPasswordValue"></code><button id="resetPasswordCopy">c</button></div><div id="pagination"></div>`;
async function userList(response) {
  const code = templateSnippet('site/user-list.html', '    $(function(){\n        // 계정 삭제', '    </script>').replace('[[${totalPageCount}]]', '1').replace('/*[[#{site.user.resetPasswordFailed}]]*/ ""', '"재설정 실패"');
  const page = await pageWith({ html: USERS, scripts: [reply(...response), { content: `yona.Pagination = { update() {} }; window.__modals = []; bootstrap.Modal.getOrCreateInstance = (el) => ({ show() { __modals.push('show ' + el.id); }, hide() { __modals.push('hide ' + el.id); } });` }, 'esm/Request.js', { content: 'window.__reloads = 0; yona.Request.navigation.reload = () => { __reloads++; };' }, { content: code }] });
  return page;
}

export const tests = [
  { name: '입력란의 pattern은 브라우저가 쓰는 정규식(v 플래그)으로 읽힌다', run() {
    const found = files.flatMap((f) => [...fs.readFileSync(path.join(TEMPLATES, f), 'utf8').matchAll(/\spattern="([^"$]+(?:\$(?!\{)[^"$]*)*)"/g)].map((m) => [f, m[1]]));
    assert.ok(found.length >= 2, `찾은 pattern ${found.length}개`);
    for (const [file, pattern] of found) { let re; try { re = new RegExp(`^(?:${pattern})$`, 'v'); } catch (e) { assert.fail(`${file}: ${e.message}`); } if (/members/.test(file)) { assert.ok(re.test('kim-lee_1.가'), file); assert.ok(!re.test('a b!'), file); } }
  } },
  { name: '사용자 목록: 삭제 확인 창은 이름을 HTML이 아니라 글자로 보인다', async run() {
    const page = await userList([200, 'text/plain', '']); await page.click('[data-toggle=account-delete]'); await settle(page);
    assert.equal(await page.textContent('#userInfo'), '<img src=x onerror=window.__pwned=1>(kim)'); assert.equal(await page.evaluate(() => window.__pwned), undefined); await page.close();
  } },
  { name: '사용자 목록: 삭제에 실패하면 확인 창을 닫고 404와 403은 다시 읽고 나머지는 알린다', async run() {
    for (const [status, reloads, alerts] of [[404, 1, 0], [403, 1, 0], [500, 0, 1]]) {
      const page = await userList([status, 'text/plain', '']); await page.click('[data-toggle=account-delete]'); await page.click('#accountToggleBtn'); await settle(page);
      const r = await page.evaluate(() => [__modals, __reloads, (window.__alerts || []).length]); await page.close(); assert.deepEqual(r, [['show alertDeletionWrap', 'hide alertDeletionWrap'], reloads, alerts], String(status));
    }
  } },
  { name: '사용자 목록: 비밀번호 재설정이 JSON이 아닌 오류로 실패해도 알린다', async run() {
    for (const [response, message] of [[[502, 'text/html', '<html>Bad Gateway</html>'], '재설정 실패<br>error.internalServerError'], [[403, 'application/json', '{"reason":"<b>안 됨</b>"}'], '재설정 실패<br>&lt;b&gt;안 됨&lt;/b&gt;']]) {
      const page = await userList(response); await page.click('[data-toggle=reset-password]'); assert.equal(await page.textContent('#resetPasswordTarget'), 'kim'); await page.click('#resetPasswordGo'); await settle(page);
      assert.deepEqual(await page.evaluate(() => window.__alerts || []), [message]); assert.deepEqual(page.errors, []); assert.equal(await page.evaluate(() => document.getElementById('resetPasswordGo').disabled), false); await page.close();
    }
  } },
  { name: '포크: 복제 요청이 실패하면 진행 막대를 끝내고 알린 뒤 풀 리퀘스트 목록으로 간다', async run() {
    const code = inline(templateSnippet('pullrequest/clone.html', '    $(function(){\n        NProgress.start();', '</script>')).replace('location.replace(url)', '__moved.push(url)').replace(/\/\*\[\[@\{[^\n]*\]\]\*\/ ""/, '"/o/p/pullRequests"').replace('/*[[${cloneUrl}]]*/ ""', '"/o/p/clone"').replace('}, 3000);', '}, 0);');
    for (const response of [[504, 'text/html', '<html>timeout</html>'], [403, 'text/html', '']]) {
      const page = await pageWith({ scripts: [reply(...response), { content: 'window.__moved = []; window.__bar = []; window.NProgress = { start() { __bar.push("start"); }, done() { __bar.push("done"); } }; $yona.alert = (m, after) => { __bar.push("alert"); after && after(); };' }, { content: code }] });
      await settle(page); const r = await page.evaluate(() => [__bar, __moved]); assert.deepEqual(page.errors, []); await page.close(); assert.deepEqual(r, [['start', 'done', 'alert'], ['/o/p/pullRequests']], String(response[0]));
    }
  } },
  { name: '위키 편집: 고친 뒤 삭제하면 떠나기 경고를 다시 띄우지 않고, 삭제 확인을 취소하면 경고가 남는다', async run() {
    const code = templateSnippet('wiki/edit.html', '    // 저장하지 않고 떠나면 경고한다', '</script>').replace('[[${errorKey != null}]]', 'false'), confirmCode = templateSnippet('common/scripts.html', '    document.addEventListener("submit"', '</script>');
    for (const [accept, warned] of [[true, false], [false, true]]) {
      const page = await pageWith({ html: '<form class="wiki-form"><input name="title"><textarea name="content"></textarea></form><form class="wiki-delete-form" data-confirm="삭제?"><button class="wiki-delete">d</button></form>', scripts: [{ content: `window.confirm = () => ${accept};` }, { content: confirmCode }, { content: code }, { content: 'document.addEventListener("submit", (e) => e.preventDefault());' }] });
      await page.fill('textarea', '고침'); await page.click('.wiki-delete');
      const r = await page.evaluate(() => { const e = new Event('beforeunload', { cancelable: true }); window.dispatchEvent(e); return e.defaultPrevented; }); await page.close(); assert.equal(r, warned, `확인 ${accept}`);
    }
  } },
];

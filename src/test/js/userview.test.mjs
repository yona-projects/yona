// 사용자 보기 화면(`esm/service/user.View.js`)의 탭 기억을 시험한다.
import assert from 'node:assert/strict';
import { pageWith } from './harness.mjs';

export const tests = [
  {
    name: '탭을 바꾸면 주소에 바뀐 탭을 기억하고 하위 탭은 무시한다 (v1_6은 처음 탭으로 돌아갔다, 고쳤다 user-F4)',
    async run() {
      const html = `<input id="daysAgoBtn" value="5">
        <a id="t1" href="#issues" data-bs-toggle="tab">이슈</a><a id="t2" href="#projects" data-bs-toggle="tab">프로젝트</a>
        <a id="sub" href="#closedIssues" data-bs-toggle="tab">닫힘</a>`;
      const page = await pageWith({ html, scripts: ['common/yona.Common.js', 'esm/service/user.View.js'] });
      const seen = await page.evaluate(() => {
        const urls = [];
        const orig = history.replaceState.bind(history);
        history.replaceState = (st, t, url) => { urls.push(String(url)); return orig(st, t, url); };
        window.Messages = (k) => k; window._initTwoColumnMode = () => {};
        new yona.user.View({ sTabSelected: 'issues' });
        const shown = (id) => document.getElementById(id).dispatchEvent(new CustomEvent('shown.bs.tab', { bubbles: true }));
        shown('t2');                                  // 프로젝트 탭으로 바꾼다
        shown('sub');                                 // 하위 탭은 무시한다
        return urls;
      });
      await page.close();
      assert.deepEqual(seen, ['?daysAgo=5&selected=projects'], '바뀐 탭이 기억되지 않았거나 하위 탭이 섞였다');
    }
  },
  {
    name: 'daysAgo에서 Enter를 누르면 바꾼 탭의 주소로 이동한다 (v1_6은 처음 탭으로 돌아갔다, 고쳤다 user-F4)',
    async run() {
      const html = `<input id="daysAgoBtn" value="5"><a id="t2" href="#projects" data-bs-toggle="tab">프로젝트</a>`;
      const page = await pageWith({ html, url: 'http://t.test/admin?daysAgo=14&selected=issues&groups=a%2Cb', scripts: ['common/yona.Common.js', 'esm/service/user.View.js'] });
      await page.evaluate(() => {
        window.Messages = (k) => k; window._initTwoColumnMode = () => {};
        new yona.user.View({ sTabSelected: 'issues' });
        document.getElementById('t2').dispatchEvent(new CustomEvent('shown.bs.tab', { bubbles: true }));
      });
      assert.equal(page.documents.length, 1, '탭을 바꾸는 것만으로는 이동하지 않는다');
      await page.fill('#daysAgoBtn', '30');
      await Promise.all([page.waitForRequest((r) => r.isNavigationRequest(), { timeout: 5000 }), page.press('#daysAgoBtn', 'Enter')]);
      await page.waitForLoadState('load');
      assert.deepEqual(page.documents.slice(1), ['http://t.test/admin?daysAgo=30&selected=projects&groups=a%2Cb']);
      assert.deepEqual(page.errors, []);
      await page.close();
    }
  },
  {
    name: '지켜보기와 그만두기에 실패하면 한 일에 맞는 이름으로 알린다',
    async run() {
      const page = await pageWith({ html: '<a class="watchBtn" id="w" href="/o/p/watch">지켜보기</a><a class="watchBtn" id="u" href="/o/p/unwatch">그만두기</a>', scripts: ['common/yona.Common.js', 'esm/service/user.View.js'] });
      const said = await page.evaluate(async () => {
        const out = []; window.Messages = (k, a) => (a ? k + ':' + a : k); window._initTwoColumnMode = () => {}; $yona.notify = (m) => out.push(m);
        yona.http.ajax = (url, o) => { o.error({ status: 500, statusText: 'x' }); return Promise.resolve(); };
        new yona.user.View({ sTabSelected: 'issues' });
        for (const id of ['w', 'u']) { document.getElementById(id).click(); await new Promise((r) => setTimeout(r, 20)); }
        return out;
      });
      await page.close(); assert.deepEqual(said, ['error.failedTo:project.watch', 'error.failedTo:project.unwatch']);
    }
  },
  {
    name: '로그인하지 않은 사람의 지켜보기는 요청하지 않고 로그인 창에 맡긴다',
    async run() {
      const page = await pageWith({ html: '<a class="watchBtn" id="w" href="/o/p/watch" data-login="required">지켜보기</a>', scripts: ['common/yona.Common.js', 'esm/service/user.View.js'] });
      const out = await page.evaluate(() => {
        let sent = 0, asked = 0; window._initTwoColumnMode = () => {}; yona.http.ajax = () => { sent++; return Promise.resolve(); };
        $(document.body).on('click', '[data-login="required"]', (e) => { asked++; e.preventDefault(); });
        new yona.user.View({ sTabSelected: 'issues' }); document.getElementById('w').click(); return [sent, asked];
      });
      await page.close(); assert.deepEqual(out, [0, 1]);
    }
  }
];

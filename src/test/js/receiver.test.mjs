import assert from 'node:assert/strict';
import { pageWith } from './harness.mjs';

const HTML = '<form><textarea id="t"></textarea><input class="parentCommentId"><div class="notification-receiver-list">기존</div></form>';
const STUBS = { content: 'window.NProgress = { done: function () {} };' };

async function run(response) {
  const page = await pageWith({ html: HTML, scripts: [STUBS, 'esm/ReceiverList.js'] });
  const out = await page.evaluate(async (resp) => {
    ((window.yona = window.yona || {}).http = (window.yona.http || {})).ajax = function () { var d = $.Deferred(); setTimeout(function () { d.resolve(resp); }, 0); return d.promise(); };
    findNotiReceiversHandler($('#t'), '/r');
    await new Promise((r) => setTimeout(r, 50));
    return $('.notification-receiver-list').html();
  }, response);
  const errors = page.errors; await page.close();
  return { out, errors };
}

export const tests = [
  { name: '수신자의 이름과 아이디에 든 HTML은 실행되지 않고 글자로 보인다', async run() {
    const bad = '<img src=x onerror=window.__xss=1>"';
    const page = await pageWith({ html: HTML, scripts: [STUBS, 'esm/ReceiverList.js'] });
    const r = await page.evaluate(async (bad) => { yona.http.ajax = () => Promise.resolve({ receivers: [{ name: bad, loginId: bad, pureNameOnly: bad }, ...Array.from({ length: 11 }, (_, i) => ({ name: 'z' + i, loginId: 'z' + i, pureNameOnly: 'z' + i }))] });
      findNotiReceiversHandler($('#t'), '/r'); await new Promise((x) => setTimeout(x, 150));
      const spans = $('.notification-receiver-list span'); return { xss: window.__xss === 1, imgs: $('.notification-receiver-list img').length, first: spans.first().text(), title: spans.first().attr('title'), count: spans.length, last: spans.last().text() }; }, bad);
    assert.deepEqual(page.errors, []); await page.close(); assert.deepEqual(r, { xss: false, imgs: 0, first: bad, title: `${bad} @${bad}`, count: 11, last: '+2' });
  } },
  { name: '초점이 여러 번 드나들어도 입력을 멈추면 한 번만 조회하고, 전역 이름으로 뗄 수 있다', async run() {
    const page = await pageWith({ html: HTML, scripts: [STUBS, 'esm/ReceiverList.js'] });
    const r = await page.evaluate(async () => { let n = 0; yona.http.ajax = () => { n++; return Promise.resolve({}); };
      for (let i = 0; i < 4; i++) findNotiReceiversHandler($('#t'), '/r');
      n = 0; $('#t').trigger('keyup'); await new Promise((x) => setTimeout(x, 1200)); const once = n;
      n = 0; unbindFindNotiReceiversHandler($('#t')); $('#t').trigger('keyup'); await new Promise((x) => setTimeout(x, 1200)); return [once, n]; });
    await page.close(); assert.deepEqual(r, [1, 0]);
  } },
  { name: '수신자가 없는 응답({})이어도 오류 없이 기존 표시를 유지한다 (C009)', async run() {
    const r = await run({});
    assert.deepEqual(r.errors, [], r.errors.join(' / ')); assert.equal(r.out, '기존');
  } },
  { name: '응답이 비어 있어도(null) 오류 없이 기존 표시를 유지한다 (C009)', async run() {
    const r = await run(null);
    assert.deepEqual(r.errors, [], r.errors.join(' / ')); assert.equal(r.out, '기존');
  } },
  { name: '수신자가 있으면 이름순으로 표시한다', async run() {
    const r = await run({ receivers: [{ name: 'b', loginId: 'b', pureNameOnly: 'B' }, { name: 'a', loginId: 'a', pureNameOnly: 'A' }] });
    assert.ok(r.out.indexOf('>A<') < r.out.indexOf('>B<'), r.out);
  } },
  { name: '늦게 온 앞 조회의 응답과 실패는 버리고 마지막 조회의 수신자만 보인다', async run() {
    const page = await pageWith({ html: HTML, scripts: [STUBS, 'esm/ReceiverList.js'] });
    const r = await page.evaluate(async () => {
      const replies = []; yona.http.ajax = () => new Promise((ok, bad) => replies.push({ ok, bad })); const user = (n) => ({ name: n, loginId: n, pureNameOnly: n }); const tick = () => new Promise((x) => setTimeout(x, 20)); const text = () => $('.notification-receiver-list').text(); const out = [];
      for (let i = 0; i < 3; i++) findNotiReceiversHandler($('#t'), '/r');
      replies[2].ok({ receivers: [user('kim'), user('lee')] }); await tick(); out.push(text()); replies[0].ok({ receivers: [user('kim')] }); replies[1].bad({ status: 500, statusText: 'e', responseText: '' }); await tick(); out.push(text(), (window.__alerts || []).length); return out;
    });
    assert.deepEqual(page.errors, []); await page.close(); assert.deepEqual(r, ['kimlee', 'kimlee', 0]);
  } },
];

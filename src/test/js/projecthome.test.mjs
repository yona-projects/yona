// 프로젝트 홈 스크립트(yona.project.Home.js)의 살아 있는 동작을 고정한다. 사라진 프로젝트 라벨 편집 코드를 지운 뒤에도(D-97, A-402)
// 저장소 주소 선택, 복사, 설명 수정, 설명 저장이 그대로 동작해야 한다.
import assert from 'node:assert/strict';
import { pageWith, templateSnippet } from './harness.mjs';

/** 설명과 설명 편집 영역은 템플릿의 마크업을 그대로 쓴다. `hidden`과 `data-toggle`이 붙은 요소가 제품의 검사와 맞아야 하기 때문이다. */
const DESCRIPTION = templateSnippet('project/home.html', '<div class="project-description" data-toggle', '<div th:if="${projectView.menuSetting.code}"');
const HTML = `
  <div class="project-page-wrap">
    <input id="repositoryURL" value="https://yona.test/acme/web.git">
    <button data-toggle="cloneURL"></button>
    <input id="cloneURL" value="https://yona.test/acme/web.git"><button id="cloneURLBtn"></button>
    <div>${DESCRIPTION}
    <div id="alertLeave"></div><button id="projectLeaveBtn" data-href="/acme/web/leave"></button><button id="leaveBtn"></button>
  </div>`;

const STUBS = `
  window.__copied = []; window.__notified = []; window.__rendered = []; window.__ajax = [];
  yona.Clipboard = { copy: function (v) { window.__copied.push(v); return Promise.resolve(true); } };
  yona.Markdown = { render: function (el, text) { window.__rendered.push(text); } };
  yona.Common = { notify: function (m) { window.__notified.push(m); } };
  $yona.notify = function () {};
  ((window.yona = window.yona || {}).http = (window.yona.http || {})).ajax = function (opts) { window.__ajax.push(opts); return Promise.resolve({ overview: '새 설명' }); };
`;

async function open() {
  return pageWith({ html: HTML, scripts: [{ content: STUBS }, { content: HIDDEN }, 'esm/service/project.Home.js'] });
}

/** 설명 보기와 편집 영역이 숨겨져 있는지이다. */
const HIDDEN = `window.hidden = () => ({ view: $('.project-description').hasClass('hidden'), edit: $('.project-description-edit').hasClass('hidden') });
  window.editButton = () => $('[data-toggle="description-edit"]'); window.cancelButton = () => $('[data-toggle="description-cancel"]');`;

export const tests = [
  { name: '프로젝트 홈: 초기화는 오류 없이 끝난다', async run() {
    const page = await open();
    await page.evaluate(() => { new yona.project.Home({ sURLProject: '/acme/web', sRepoURL: 'x' }); });
    const errors = page.errors; await page.close();
    assert.deepEqual(errors, []);
  } },
  { name: '프로젝트 홈: 복사 단추는 저장소 주소를 복사하고 알린다', async run() {
    const page = await open();
    const out = await page.evaluate(async () => {
      new yona.project.Home({ sURLProject: '/acme/web' });
      document.getElementById('cloneURLBtn').click();
      await new Promise((r) => setTimeout(r, 30));
      return { copied: window.__copied, notified: window.__notified };
    });
    await page.close();
    assert.deepEqual(out.copied, ['https://yona.test/acme/web.git']);
    assert.deepEqual(out.notified, ['code.copyUrl.copied']);
  } },
  { name: '프로젝트 홈: 설명 수정과 취소는 두 영역을 바꿔 보인다', async run() {
    const page = await open();
    const out = await page.evaluate(() => {
      new yona.project.Home({ sURLProject: '/acme/web' });
      const before = hidden();
      editButton().trigger('click'); const editing = hidden();
      cancelButton().trigger('click'); const cancelled = hidden();
      return { before, editing, cancelled };
    });
    await page.close();
    assert.deepEqual(out.before, { view: false, edit: true });
    assert.deepEqual(out.editing, { view: true, edit: false });
    assert.deepEqual(out.cancelled, { view: false, edit: true });
  } },
  { name: '프로젝트 홈: 설명 저장은 PUT으로 보내고 돌아온 설명을 그린 뒤 편집을 닫는다', async run() {
    const page = await open();
    const out = await page.evaluate(async () => {
      new yona.project.Home({ sURLProject: '/acme/web' });
      editButton().trigger('click');
      $('#project-description-input').val('새 설명');
      $('#descriptionSaveBtn').trigger('click');
      await new Promise((r) => setTimeout(r, 20)); // 응답을 await로 받으므로 그리기가 한 틱 뒤에 일어난다
      return { ajax: window.__ajax.map((a) => ({ url: a.url, method: a.method, data: a.data, contentType: a.contentType })), rendered: window.__rendered, hidden: hidden() };
    });
    await page.close();
    assert.deepEqual(out.ajax, [{ url: '/acme/web', method: 'put', data: '{"overview":"새 설명"}', contentType: 'application/json' }]);
    assert.deepEqual(out.rendered, ['새 설명']);
    assert.deepEqual(out.hidden, { view: false, edit: true }, '저장한 뒤 편집이 닫힌다');
  } },
  { name: '프로젝트 홈: 답을 기다리는 사이 취소하면 편집을 다시 열지 않고, 더 고쳤으면 편집을 닫지 않는다', async run() {
    for (const [action, expected] of [['cancel', { view: false, edit: true }], ['type', { view: true, edit: false }]]) {
      const page = await open();
      const out = await page.evaluate(async (action) => {
        let answer; yona.http.ajax = (opts) => { window.__ajax.push(opts); return new Promise((r) => { answer = r; }); };
        new yona.project.Home({ sURLProject: '/acme/web' });
        editButton().trigger('click');
        $('#project-description-input').val('새 설명');
        $('#descriptionSaveBtn').trigger('click');
        if (action === 'cancel') cancelButton().trigger('click'); else $('#project-description-input').val('새 설명을 더 고쳤다');
        answer({ overview: '새 설명' });
        await new Promise((r) => setTimeout(r, 20));
        return { sent: window.__ajax.length, rendered: window.__rendered, hidden: hidden() };
      }, action);
      await page.close();
      assert.equal(out.sent, 1); assert.deepEqual(out.rendered, ['새 설명']);
      assert.deepEqual(out.hidden, expected, action);
    }
  } },
  { name: '프로젝트 홈: 설명 입력란에서 Enter를 누르면 저장한다 (v1.6은 아무 일도 없었다, 고쳤다, project-F14)', async run() {
    const page = await open();
    const out = await page.evaluate(async () => {
      new yona.project.Home({ sURLProject: '/acme/web' });
      $('#project-description-input').val('엔터 설명');
      const evt = $.Event('keydown', { key: 'Enter', which: 13, keyCode: 13 });
      $('#project-description-input').trigger(evt);
      await new Promise((r) => setTimeout(r, 20));
      return { ajax: window.__ajax.map((a) => [a.method, a.data]), prevented: evt.isDefaultPrevented() };
    });
    await page.close();
    assert.deepEqual(out.ajax, [['put', '{"overview":"엔터 설명"}']]);
    assert.equal(out.prevented, true);
  } },
  { name: '프로젝트 홈: 설명 저장이 실패하면 오류 알림을 띄우고 편집 상태를 유지한다 (v1.6은 콘솔 기록뿐이었다, 고쳤다, project-F14)', async run() {
    const page = await open();
    const out = await page.evaluate(async () => {
      window.__alerts = []; $yona.alert = (m) => window.__alerts.push(m); window.Messages = (k) => k;
      yona.http.ajax = () => Promise.reject({ status: 500, statusText: 'Server Error' });
      new yona.project.Home({ sURLProject: '/acme/web' });
      editButton().trigger('click');
      $('#descriptionSaveBtn').trigger('click');
      await new Promise((r) => setTimeout(r, 20));
      return { alerts: window.__alerts, editing: !hidden().edit };
    });
    await page.close();
    assert.deepEqual(out.alerts, ['error.internalServerError']);
    assert.equal(out.editing, true);
  } },
  { name: '프로젝트 홈: 탈퇴를 두 번 눌러도 요청은 한 번만 나간다 (v1.6은 눌러 본 횟수만큼 겹쳐 나갔다, 고쳤다, project-F10)', async run() {
    const page = await open();
    const out = await page.evaluate(async () => {
      window.bootstrap = { Modal: { getOrCreateInstance: () => ({ show() {}, hide() {} }) } };
      yona.http.ajax = (url, o) => { window.__ajax.push({ url, method: o.method }); return Promise.resolve('{"location":"/acme/web"}'); };
      new yona.project.Home({ sURLProject: '/acme/web' });
      document.location.replace = () => {};
      $('#projectLeaveBtn').trigger('click'); $('#projectLeaveBtn').trigger('click');
      $('#leaveBtn').trigger('click');
      await new Promise((r) => setTimeout(r, 20));
      return window.__ajax.filter((a) => a.method === 'delete').length;
    });
    await page.close();
    assert.equal(out, 1);
  } },
];

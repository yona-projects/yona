// 화면을 연 뒤 세션이 끝났거나 2단계 인증이 의무가 되면, 요청이 로그인 화면이나 2단계 인증 설정 화면으로 넘어간다(A-768).
// 상태나 본문으로 문구를 고르는 실패 처리기가 다른 까닭을 대지 않고 넘어간 까닭을 그대로 보이는지 확인한다.
import assert from 'node:assert/strict';
import { pageWith, templateSnippet, FAKE_XHR } from './harness.mjs';

const TYPEAHEAD = { content: 'window.yona.ui = window.yona.ui || {}; yona.ui.Typeahead = function () {};' };
const MODALS = '<div id="alertLeave"></div><div id="alertDeletion"></div><div id="alertTransfer"></div><div id="alertChangeVCS"></div>';
const MEMBERS = '<div class="members"><a id="d" data-action="delete" data-href="/m"></a><div class="btn-group"><input type="hidden" name="roleof-kim" value="2"><ul><li data-value="2"><a id="r" data-action="apply" data-href="/m" data-loginId="kim"></a></li></ul></div></div><button id="deleteBtn"></button><form id="addNewMember" action="/m"><input id="loginId"><button id="s"></button></form>';
const reset = templateSnippet('site/user-list.html', 'var resetPasswordUrl = null;', "document.getElementById('resetPasswordResult').addEventListener").replace(/\/\*\[\[[\s\S]*?\]\]\*\//g, '');

const verify = templateSnippet('audit/list.html', '    (function () {\n        var button = document.querySelector(".audit-verify");', '</script>');
const attach = templateSnippet('wiki/edit.html', '        var input = document.querySelector(".wiki-attach-input");', '    })();');

const clone = templateSnippet('pullrequest/clone.html', '    $(function(){\n        NProgress.start();', '</script>').replace(/\/\*\[\[@\{[^\n]*\]\]\*\//, '').replace('}, 3000);', '}, 0);').replace('location.replace(url)', '0').replace("[(${helper.escapedMessage('fork.failed')})]", 'fork.failed');
const PULL = '<form class="nm"><input id="fp" value="1"><input id="tp" value="2"><input id="fb" value="a"><input id="tb" value="b"><input id="title"><textarea id="body"></textarea></form><div id="status"></div>';

const CASES = [
  ['풀 리퀘스트 병합 결과', PULL, [{ content: 'window.temporarySaveHandler = () => {}; yona.Files = { getUploader: () => null, destroyUploader() {} }; yona.Attachments = function () {};' }, 'esm/service/git.Write.js'], () => { new yona.git.Write({ mergeResultURL: '/mr', fromProject: $('#fp'), toProject: $('#tp'), fromBranch: $('#fb'), toBranch: $('#tb'), state: 'OPEN' }); setTimeout(() => window.__shown.push($('#status').text()), 30); }],
  ['포크', '', [], new Function(clone)],
  ['감사 기록 검증', '<button class="audit-verify" data-url="/v"></button><p class="audit-verify-result" data-failed="실패"></p>', [], new Function(`${verify}; document.querySelector('.audit-verify').click(); setTimeout(() => window.__shown.push(document.querySelector('.audit-verify-result').textContent), 30);`)],
  ['위키 첨부', '<input type="file" class="wiki-attach-input" data-upload-url="/w"><p class="wiki-attach-error" data-message="실패"></p>', [], new Function(`(function () { ${attach} })(); const files = new DataTransfer(); files.items.add(new File(['x'], 'a.txt')); const box = document.querySelector('.wiki-attach-input'); box.files = files.files; box.dispatchEvent(new Event('change')); setTimeout(() => window.__shown.push(document.querySelector('.wiki-attach-error').textContent), 30);`)],
  ['프로젝트 탈퇴', '<a id="projectLeaveBtn" data-href="/l"></a><button id="leaveBtn"></button>', ['esm/service/project.Home.js'], () => { new yona.project.Home({}); $('#projectLeaveBtn').trigger('click'); $('#leaveBtn').trigger('click'); }],
  ['프로젝트 설명 저장', '<input id="project-description-input"><button id="descriptionSaveBtn"></button>', ['esm/service/project.Home.js'], () => { new yona.project.Home({ sURLProject: '/p' }); $('#descriptionSaveBtn').trigger('click'); }],
  ['프로젝트 가입', '<a id="enrollBtn" href="/e"></a>', ['esm/service/project.Global.js'], () => { new yona.project.Global({}); $('#enrollBtn').trigger('click'); }],
  ['조직 가입', '<a id="enrollBtn" href="/e"></a>', ['esm/service/organization.Global.js'], () => { new yona.organization.Global({}); $('#enrollBtn').trigger('click'); }],
  ['조직 탈퇴', '<a id="groupLeaveBtn" data-href="/l"></a><button id="leaveBtn"></button>', ['esm/service/organization.View.js'], () => { new yona.organization.View({}); $('#leaveBtn').trigger('click'); }],
  ['조직 삭제', '<input id="deleteConfirmName" value="o"><button id="btnDeleteExec"></button>', ['esm/service/organization.Delete.js'], () => { new yona.organization.Delete({ sDeleteURL: '/o', sOrgName: 'o', sHomeURL: '#h' }); $('#btnDeleteExec').prop('disabled', false).trigger('click'); }],
  ['조직 구성원 삭제', MEMBERS, [TYPEAHEAD, 'esm/service/member.Role.js', 'esm/service/organization.Member.js'], () => { new yona.organization.Member({}); $('#d').trigger('click'); $('#deleteBtn').trigger('click'); }],
  ['조직 역할 변경', MEMBERS, [TYPEAHEAD, 'esm/service/member.Role.js', 'esm/service/organization.Member.js'], () => { new yona.organization.Member({}); $('#r').trigger('click'); }],
  ['프로젝트 구성원 추가', MEMBERS, [TYPEAHEAD, 'esm/service/member.Role.js', 'esm/service/project.Member.js'], () => { new yona.project.Member({}); $('#s')[0].click(); }],
  ['프로젝트 구성원 삭제', MEMBERS, [TYPEAHEAD, 'esm/service/member.Role.js', 'esm/service/project.Member.js'], () => { $yona.ajaxConfirm = (m, o) => { yona.http.ajax(o); }; new yona.project.Member({}); $('#d').trigger('click'); }],
  ['프로젝트 역할 변경', MEMBERS, [TYPEAHEAD, 'esm/service/member.Role.js', 'esm/service/project.Member.js'], () => { new yona.project.Member({}); $('#r').trigger('click'); }],
  ['프로젝트 이관', '<input id="transferConfirmName" value="o/p"><input id="owner" value="n"><button id="btnTransferExec"></button>', ['esm/service/project.Transfer.js'], () => { new yona.project.Transfer({ sTransferURL: '/t', sProjectName: 'o/p' }); $('#btnTransferExec').prop('disabled', false).trigger('click'); }],
  ['저장소 종류 변경', '<input id="vcsConfirmName" value="o/p"><button id="btnChangeVCSExec"></button>', ['esm/service/project.ChangeVCS.js'], () => { new yona.project.ChangeVCS({ sTransferURL: '/t', sProjectName: 'o/p' }); $('#btnChangeVCSExec').prop('disabled', false).trigger('click'); }],
  ['전체 메일', '<input type="radio" name="mailingType" value="all" checked><button id="write-email"></button>', [TYPEAHEAD, 'esm/service/site.MassMail.js'], () => { new yona.site.MassMail({ sURLMailList: '/m' }); $('#write-email').trigger('click'); }],
  ['비밀번호 초기화', '<b id="resetPasswordTarget">kim</b><button id="resetPasswordGo"></button><div id="resetPasswordConfirm"></div>', [{ content: `${reset}\nresetPasswordUrl = '/r';` }], () => { document.getElementById('resetPasswordGo').click(); }],
];

export const tests = [
  ...CASES.map(([name, html, scripts, start]) => ({ name: `${name}: 넘어간 까닭을 그대로 알린다`, run: async () => {
    for (const [path, reason] of [['/users/loginform?redirectUrl=%2Fx', 'user.login.alert'], ['/user/editform/two-factor', 'twoFactor.enforced']]) {
      const page = await pageWith({ html: html + MODALS, scripts: ['common/yona.Common.js', ...scripts] });
      await page.evaluate((to) => {
        window.__shown = []; window.Messages = (k) => k; window.NProgress = { start() {}, done() {} };
        window.bootstrap = { Modal: { getOrCreateInstance: () => ({ show() {}, hide() {} }) } };
        $yona.alert = $yona.notify = (m) => { window.__shown.push(String(m).replace(/^<br>/, '')); };
        window.fetch = () => Promise.resolve({ ok: true, status: 200, statusText: 'OK', redirected: true, url: 'http://t.test' + to, headers: new Headers({ 'Content-Type': 'text/html' }), text: () => Promise.resolve('<html>') });
      }, path);
      await page.evaluate(start); await page.waitForTimeout(60);
      const shown = await page.evaluate(() => window.__shown); await page.close();
      assert.deepEqual(shown, [reason]);
    }
  } })),
  { name: '첨부 올리기: 넘어간 화면을 받으면 200 parsererror가 아니라 까닭을 알린다', run: async () => {
    const page = await pageWith({ scripts: [{ content: FAKE_XHR }, 'esm/Files.js'] });
    const error = await page.evaluate(async () => {
      window.Messages = (k) => k; $yona.formatFileSize = String; let got = null;
      yona.Files.init({ sUploadURL: '/up' }); yona.Files.attach({ errorUpload: (d) => { got = d.oRes; } }, 'ns'); yona.Files.uploadFile(new File(['x'], 'a.txt'), 'ns');
      const x = window.__xhrs[0]; x.responseURL = 'http://t.test/users/loginform'; x.finish(200, 'OK', 'text/html', '<html>');
      await new Promise((r) => setTimeout(r, 30)); return got && [got.status, got.statusText];
    });
    await page.close(); assert.deepEqual(error, [401, 'user.login.alert']);
  } },
];

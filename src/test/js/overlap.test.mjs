// 서버 요청이 겹치거나 응답이 늦게 올 때를 고정한다. 요청마다 응답을 시험이 정한 순서로 보내며, 겹칠 수 있는 요청은 두 순서를 모두 확인한다.
// 네 가지를 본다: 앞 요청의 늦은 응답이 뒤의 선택을 덮지 않는다, 실패하면 서버에 저장된 값으로만 되돌린다,
// 요청하는 동안 바뀐 화면의 값을 응답 처리에서 다시 읽지 않는다, 두 번 눌러도 같은 요청이 두 번 가지 않는다.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { launch, pageWith, templateSnippet, JS, ROOT } from './harness.mjs';

/** 응답을 시험이 직접 보내는 `fetch`와 화면 스크립트가 쓰는 전역의 대역이다. */
const SERVER = { content: `
  window.Messages = function (k) { return [].slice.call(arguments).join('|'); };
  window.requests = [];
  window.fetch = function (url, init) {
    init = init || {};
    return new Promise(function (resolve) {
      window.requests.push({ url: String(url), method: (init.method || 'GET').toUpperCase(), body: init.body, reply: function (status, body, headers) {
        const text = body === undefined ? '' : (typeof body === 'string' ? body : JSON.stringify(body));
        resolve(new Response(status === 204 ? null : text, { status: status, statusText: 'S' + status, headers: Object.assign({ 'Content-Type': typeof body === 'object' ? 'application/json' : 'text/html' }, headers || {}) }));
        return window.tick();
      } });
    });
  };
  window.tick = function (ms) { return new Promise(function (r) { setTimeout(r, ms || 15); }); };
  window.NProgress = { bar: false, start: function () { this.bar = true; }, done: function () { this.bar = false; } };
  window.notes = []; window.alerts = []; window._initTwoColumnMode = function () {};
  window.temporarySaveHandler = window.cancelAllDraftTimers = window.removeCurrentPageTemprarySavedContent = function () {};
  $.fn.select2 = function () { return this; }; $.fn.select2.defaults = { set: function () {} };
` };
const AFTER_COMMON = { content: `
  $yona.notify = function (m) { window.notes.push(m); }; $yona.alert = $yona.showAlert = function (m) { window.alerts.push(m); };
  window.bootstrap = { Modal: { getOrCreateInstance: function (el) { return { show: function () { el.classList.add('open'); }, hide: function () { el.classList.remove('open'); } }; } } };
  yona.Files = { getUploader: function () { return null; } }; yona.Attachments = function () {}; yona.CodeCommentThread = { init: function () {} };
  yona.Markdown = { enableMarkdown: function () {}, render: function (el, text) { el.text(text); } };
` };
const open = (html, scripts = []) => pageWith({ stubs: false, html, scripts: [SERVER, 'lib/mustache.js', 'common/yona.Common.js', AFTER_COMMON, ...scripts] });

/** 입력란에 글을 쓰고, 커서의 자리를 `|`로 표시한 글을 읽는다. */
const TYPING = `window.write = (t, text) => { t.setRangeText(text, t.selectionStart, t.selectionEnd, 'end'); }; window.marked = (t) => t.value.slice(0, t.selectionStart) + '|' + t.value.slice(t.selectionStart);`;
/** 화면을 열고 [body]를 돌린 뒤 스크립트 오류가 없는지 보고 결과를 돌려준다. */
async function inPage(html, scripts, body, arg) {
  const page = await open(html, scripts);
  try { const result = await page.evaluate(body, arg); assert.deepEqual(page.errors, []); return result; } finally { await page.close(); }
}

const ASSIGNEE = '<select id="assignee"><option value="a" selected>a</option><option value="b">b</option><option value="c">c</option></select>';
/** 저장된 값이 a인 선택 상자에서 b와 c를 이어 고르고, 두 요청의 결과가 [first], [second]일 때 화면에 남아야 하는 값이다. */
const SAVE_CASES = [[500, 200, 'c'], [200, 500, 'b'], [500, 500, 'a'], [200, 200, 'c']];

/** 코드 목록 화면. 폴더 a와 c가 있다. */
const codeRow = (p) => `<div class="row listitem" data-path="${p}"><a data-type="folder" data-targetpath="${p}" href="/b/${p}">${p}</a></div>`;
const CODE_HTML = `<style>i{}</style><script id="tplFileListItem" type="text/x-yona-template"><div class="row listitem" data-path="\${targetPath}"><a data-targetPath="\${targetPath}" data-type="\${type}">\${fileName}</a></div></script><div id="breadcrumbs"></div><select id="branches"></select><div class="code-viewer-wrap">${codeRow('a')}${codeRow('c')}</div>`;

export const tests = [
  { name: 'sendOnce: 끝나기 전에는 다시 보내지 않고, 화면을 떠나는 요청은 성공하면 잠근 채 두고 실패하거나 떠나지 않게 되면 푼다', run: async () => {
    const r = await inPage('', [], async () => {
      const { sendOnce } = yona.util; const result = {}; const settle = { ok: () => Promise.resolve(), no: () => Promise.resolve(false), bad: () => Promise.reject({ status: 500 }) };
      const count = async (how, leaves, between = async () => {}) => { const target = {}; let sent = 0; let finish; const go = () => sendOnce(target, () => { sent++; return new Promise((r) => { finish = r; }).then(settle[how]); }, leaves); go(); go(); const together = sent; finish(); await tick(); await between(); go(); return [together, sent]; };
      result.stays = await count('ok', false); result.leaves = await count('ok', true); result.gaveUp = await count('no', true); result.failed = await count('bad', true);
      result.cameBack = await count('ok', true, async () => { window.dispatchEvent(new PageTransitionEvent('pageshow', { persisted: true })); });
      const ask = (prompt) => async () => { const e = document.createEvent('BeforeUnloadEvent'); e.initEvent('beforeunload', false, true); const stop = (evt) => { if (prompt) evt.preventDefault(); }; window.addEventListener('beforeunload', stop); window.dispatchEvent(e); window.removeEventListener('beforeunload', stop); await tick(1300); };
      result.cancelled = await count('ok', true, ask(true)); result.notAsked = await count('ok', true, ask(false));
      const real = window.setTimeout; window.setTimeout = (f, ms) => real(f, ms >= 10000 ? 30 : ms); result.stuck = await count('ok', true, ask(false)); return result;
    });
    assert.deepEqual(r, { stays: [1, 2], leaves: [1, 1], gaveUp: [1, 2], failed: [1, 2], cameBack: [1, 2], cancelled: [1, 2], notAsked: [1, 1], stuck: [1, 2] });
  } },
  { name: '이탈 취소: 요청 단추로 성공한 뒤 이탈 확인창에서 머무르면 다시 보낼 수 있고, 답을 기다리는 다른 요청은 그대로 잠겨 있다', run: async () => {
    const r = await inPage('<button id="a" data-request-method="post" data-request-uri="/a"></button><button id="b" data-request-method="post" data-request-uri="/b"></button>', ['esm/Request.js'], async () => {
      yona.Request.navigation = { to: () => {}, reload: () => {} }; yona.Request.bind(document); const click = (id) => document.getElementById(id).click(); click('a'); click('b'); await requests[0].reply(200, ''); click('a'); const locked = requests.length;
      const e = document.createEvent('BeforeUnloadEvent'); e.initEvent('beforeunload', false, true); const stop = (evt) => evt.preventDefault(); window.addEventListener('beforeunload', stop); window.dispatchEvent(e); window.removeEventListener('beforeunload', stop); await tick(1300);
      click('a'); click('b'); return [locked, requests.map((q) => q.url)];
    });
    assert.deepEqual(r, [2, ['/a', '/b', '/a']]);
  } },
  { name: '댓글 수정: 첨부를 지운 답이 와도 쓰던 자리에 커서가 있고, 본문에 링크가 없으면 글을 건드리지 않는다', run: async () => {
    for (const [body, typed, want] of [['ab [f.txt](/files/3) cd', 1, 'aX|b cd'], ['abcd', 2, 'abX|cd']]) {
      const page = await open(`<form><textarea>${body}</textarea><input class="temporaryUploadFiles" value="3"><div class="attached-file-marker" data-name="f.txt" data-href="/files/3" data-mime="text/plain"><button type="button" class="btn-delete" data-id="3"></button></div></form>`, ['esm/CommentAttachmentsUpdate.js']);
      await page.evaluate(TYPING); const r = await page.evaluate(async (typed) => { await tick(); const t = document.querySelector('textarea'); document.querySelector('.btn-delete').click(); await tick(); t.focus(); t.setSelectionRange(typed, typed); write(t, 'X'); await requests.at(-1).reply(200, {}); return [requests.length, marked(t)]; }, typed);
      assert.deepEqual(page.errors, []); await page.close(); assert.equal(r[0], 1); assert.equal(r[1].replace(/ +/g, ' '), want);
    }
  } },
  { name: '프로필 그림: 앞서 고른 그림의 늦은 실패는 지금 그림을 건드리지 않고, 쓰지 않는 자른 그림은 지운다', run: async () => {
    const html = '<form id="frmAvatar" class="avatar-frm"><span class="avatar-wrap"><img></span><div class="upload-progress"><div class="bar"></div></div></form><form id="frmPassword"></form><div id="avatarCropWrap"><div class="modal-body"><img></div><button class="btnSubmitCrop"></button></div>';
    const r = await inPage(html, [{ content: 'window.deleted = []; yona.Files = { h: {}, attach: function (h, id) { this.h[id] = h; }, getUploader: function () {}, deleteFile: function (o) { deleted.push(o.sURL); } }; yona.ui = { FormValidator: function () { this.setMessage = this.validate = function () {}; } }; $yona.showTab = function () {}; $yona.isImageFile = function () { return true; };' }, 'esm/service/user.Setting.js'], async () => {
      new yona.user.Setting({}); const { avatarUpload: up, avatarCropUpload: crop } = yona.Files.h; const bar = () => document.querySelector('.bar').style.width; const fail = (id) => ({ nSubmitId: id, oRes: { status: 500, statusText: 'S' } });
      up.beforeUpload({ nSubmitId: 1, oFile: {} }); up.beforeUpload({ nSubmitId: 2, oFile: {} }); up.uploadProgress({ nSubmitId: 2, nPercentComplete: 40 }); up.errorUpload(fail(1)); const late = [bar(), alerts.length]; up.errorUpload(fail(2)); const mine = [bar(), alerts.length];
      crop.beforeUpload({ nSubmitId: 3 }); $('#avatarCropWrap').trigger('hidden.bs.modal'); crop.errorUpload(fail(3)); crop.successUpload({ nSubmitId: 3, oRes: { id: 9, url: '/files/9' } }); return { late, mine, closed: [alerts.length, deleted] };
    });
    assert.deepEqual(r, { late: ['40%', 0], mine: ['0%', 1], closed: [1, ['/files/9']] });
  } },
  { name: '코드 화면: 여러 단계 경로를 읽다가 다른 폴더를 누르거나 읽지 못해도 이미 읽은 상위 목록은 보인다', run: async () => {
    for (const second of ['other', 'fail', 'self']) {
      const page = await open(CODE_HTML, ['lib/xss.js', 'esm/service/code.Browser.js']);
      const r = await page.evaluate(async (second) => {
        new yona.code.Browser({ sProjectName: 'p', sMetaInfoURL: '/m', sBasePathURL: '/b', sInitialPath: '' }); await tick(); const files = (n) => ({ data: { [n]: { type: 'folder' } } }); const of = (p) => requests.find((q) => q.url.endsWith(p));
        history.replaceState(null, '', '#a/b'); $(window).trigger('hashchange'); await of('/a').reply(200, files('b')); if (second === 'other') { history.replaceState(null, '', '#c'); $(window).trigger('hashchange'); await tick(); } else if (second === 'self') { history.replaceState(null, '', '#a'); $(window).trigger('hashchange'); await tick(); if (NProgress.bar) return ['progress']; await of('/a/b').reply(200, files('z')); if (NProgress.bar) return ['progress']; } else { await of('/a/b').reply(500, ''); }
        return $('.list-wrap').map((i, e) => e.getAttribute('data-listPath') + ':' + e.style.display).get().filter((x) => x.startsWith('a:'));
      }, second);
      assert.deepEqual(page.errors, []); await page.close(); assert.deepEqual(r, ['a:block'], second);
    }
  } },
  { name: 'saveInOrder: 차례를 기다리는 저장이 있을 때만 이탈을 확인하고, 이탈을 취소해도 순서대로 보낸다', run: async () => {
    const r = await inPage('', [], async () => {
      const asks = () => { const e = document.createEvent('BeforeUnloadEvent'); e.initEvent('beforeunload', false, true); return !window.dispatchEvent(e); };
      const sent = []; const done = {}; const save = yona.util.saveInOrder(() => {}); const go = (id) => save([], () => { sent.push(id); return new Promise((ok, no) => { done[id] = { ok, no }; }); }).catch(() => {});
      const seen = [asks()]; go('a'); await tick(); seen.push(asks()); go('b'); go('c'); await tick(); seen.push(asks()); const kept = sent.slice(); done.a.no({}); await tick(); seen.push(asks()); done.b.ok(); await tick(); seen.push(asks()); return { seen, kept, sent };
    });
    assert.deepEqual(r, { seen: [false, false, true, true, false], kept: ['a'], sent: ['a', 'b', 'c'] });
  } },
  { name: '댓글 등록: 끝나지 않은 저장이 있으면 다 끝난 뒤에 등록해 저장이 끊기지 않고, 기다리는 동안 Esc를 누르면 등록하지 않는다', run: async () => {
    const r = await inPage('<form id="comment-form"><textarea>댓글</textarea></form>', [{ content: 'window.submits = 0; window.drafts = 1; HTMLFormElement.prototype.submit = function () { submits++; }; window.removeCurrentPageTemprarySavedContent = function () { drafts = 0; };' }, 'esm/CommentForm.js'], async () => {
      await tick(); const done = []; const save = yona.util.saveInOrder(() => {}); const go = () => save([], () => new Promise((ok) => { done.push(ok); })); const submit = () => $('#comment-form').trigger('submit'); const seen = [];
      go(); go(); submit(); await tick(400); seen.push([submits, drafts]); document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', keyCode: 27, bubbles: true })); done[0](); await tick(); seen.push([submits, drafts]);
      go(); submit(); await tick(400); seen.push([submits, drafts]); done[1](); await tick(); seen.push([submits, drafts]); done[2](); await tick(); seen.push([submits, drafts]); return seen;
    });
    assert.deepEqual(r, [[0, 1], [0, 1], [0, 1], [0, 1], [1, 0]]);
  } },
  { name: '댓글 등록: 기다리던 저장이 실패하거나 그 사이 글을 비우면 등록하지 않고, 되살아난 화면이나 Esc로 그만둔 뒤에도 상태를 바꾸는 표시 없이 다시 등록할 수 있다', run: async () => {
    const html = '<form id="comment-form"><input name="withStateTransition" value="true"><textarea>댓글</textarea></form>'; const stub = { content: 'window.submits = 0; window.drafts = 1; window.watched = 0; window.states = []; HTMLFormElement.prototype.submit = function () { submits++; states.push(this.elements.withStateTransition.value); }; window.temporarySaveHandler = function () { watched++; }; window.removeCurrentPageTemprarySavedContent = function () { drafts = 0; };' };
    for (const how of ['failed', 'emptied', 'back', 'escape']) {
      const r = await inPage(html, [stub, 'esm/CommentForm.js'], async (how) => {
        await tick(); let end; const save = yona.util.saveInOrder(() => {}); const submit = () => $('#comment-form').trigger('submit'); if (how === 'failed' || how === 'emptied') save([], () => new Promise((ok, no) => { end = how === 'failed' ? no : ok; })).catch(() => {});
        submit(); await tick(400); if (how === 'emptied') $('textarea').val(''); if (end) end({}); if (how === 'back') window.dispatchEvent(new PageTransitionEvent('pageshow', { persisted: true })); if (how === 'escape') document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', keyCode: 27, bubbles: true })); await tick();
        const first = [submits, NProgress.bar], told = notes.slice(); $('textarea').val('댓글'); submit(); if (how === 'escape') { window.dispatchEvent(new PageTransitionEvent('pageshow', { persisted: true })); } await tick(400); return [first, submits, watched, states.at(-1), told];
      }, how);
      assert.deepEqual(r, how === 'back' || how === 'escape' ? [[1, false], 2, 2, '', []] : [[0, false], 1, 1, '', how === 'emptied' ? ['post.comment.empty'] : []], how);
    }
  } },
  { name: '댓글 쓰고 이슈 닫기: 올릴 때는 상태를 바꾸는 표시가 함께 가고, 공백뿐이라 막힌 뒤의 일반 등록에는 남지 않는다', run: async () => {
    const r = await inPage('<form id="comment-form"><textarea></textarea></form>', [{ content: 'window.states = []; HTMLFormElement.prototype.submit = function () { states.push(this.elements.withStateTransition.value); };' }, 'esm/CommentForm.js'], async () => {
      await tick(); $('#comment-form').prepend('<input type="hidden" name="withStateTransition">'); const close = (text) => { $('textarea').val(text); $('[name=withStateTransition]').val('true'); $('#comment-form').trigger('submit'); };
      close('  '); $('textarea').val('댓글'); $('#comment-form').trigger('submit'); await tick(400); window.dispatchEvent(new PageTransitionEvent('pageshow', { persisted: true })); close('닫는 댓글'); await tick(400); return [states, notes.length];
    });
    assert.deepEqual(r, [['', 'true'], 1]);
  } },
  { name: 'rewriteText: 지우는 링크 뒤에 비슷한 링크가 이어져도 커서가 다음 링크 안으로 들어가지 않는다', run: async () => {
    const r = await inPage('<textarea></textarea>', [], () => { const t = document.querySelector('textarea'); return [['![a.png](/3)![b.png](/4)', 5], ['x![a.png](/3)y![a.png](/3)z', 18]].map(([text, at]) => { t.value = text; t.setSelectionRange(at, at); yona.util.rewriteText(t, (x) => x.split('![a.png](/3)').join('')); return t.value.slice(0, t.selectionStart) + '|' + t.value.slice(t.selectionStart); }); });
    assert.deepEqual(r, ['|![b.png](/4)', 'xy|z']);
  } },
  { name: 'rewriteText: 커서가 지우는 글의 안이나 앞뒤에 있어도 쓰던 자리에 남는다', run: async () => {
    const r = await inPage('<textarea></textarea>', [], () => { const t = document.querySelector('textarea'); return [1, 3, 10, 20, 22].map((at) => { t.value = 'ab [f.txt](/files/3) cd'; t.setSelectionRange(at, at); yona.util.rewriteText(t, (x) => x.split('[f.txt](/files/3)').join('')); return t.value.slice(0, t.selectionStart) + '|' + t.value.slice(t.selectionStart); }); });
    assert.deepEqual(r, ['a|b  cd', 'ab | cd', 'ab | cd', 'ab | cd', 'ab  c|d']);
  } },
  { name: '확인 창의 실행 단추: 성공해 떠났다가 되살아난 화면에서 다시 누를 수 있다(이관, 저장소 종류, 프로젝트와 조직 삭제)', run: async () => {
    const html = (exec, name, modal) => `<input id="owner"><div id="${modal}"><input id="${name}"><button id="${exec}">예</button></div>`;
    for (const [exec, name, modal, scripts, make] of [
      ['btnTransferExec', 'transferConfirmName', 'alertTransfer', ['esm/service/project.Transfer.js'], () => new yona.project.Transfer({ sTransferURL: '/t', sProjectName: 'a/b' })],
      ['btnChangeVCSExec', 'vcsConfirmName', 'alertChangeVCS', ['esm/service/project.ChangeVCS.js'], () => new yona.project.ChangeVCS({ sTransferURL: '/t', sProjectName: 'a/b' })],
      ['btnDeleteExec', 'deleteConfirmName', 'alertDeletion', ['esm/Request.js', 'esm/service/project.Delete.js'], () => new yona.project.Delete({ sDeleteURL: '/t', sProjectName: 'a/b' })],
      ['btnDeleteExec', 'deleteConfirmName', 'alertDeletion', ['esm/service/organization.Delete.js'], () => new yona.organization.Delete({ sDeleteURL: '/t', sOrgName: 'a/b', sHomeURL: '#home' })]
    ]) {
      const page = await open(html(exec, name, modal), scripts); await page.evaluate(make);
      const r = await page.evaluate(async ([exec, name]) => {
        if (yona.Request) yona.Request.navigation = { to: () => {}, reload: () => {} }; const button = document.getElementById(exec); $('#' + name).val('a/b').trigger('input'); button.click(); const locked = button.disabled;
        await requests[0].reply(204, undefined, { Location: '#done' }); const still = button.disabled; window.dispatchEvent(new PageTransitionEvent('pageshow', { persisted: true })); const again = button.disabled; button.click(); return [locked, still, again, requests.length];
      }, [exec, name]);
      assert.deepEqual(page.errors, []); await page.close(); assert.deepEqual(r, [true, true, false, 2], scripts.at(-1));
    }
  } },
  { name: '이슈 타임라인: 0.5초 안에 두 번 읽으면 마지막 내용이 남고, 마지막이 지금과 같으면 바꾸지 않고 높이 고정을 푼다', run: async () => {
    const list = (t) => `<div class="timeline-list"><p>${t}</p></div>`;
    for (const [last, want] of [['new', 'new'], ['old', 'old']]) {
      const r = await inPage(`<div class="issue-info">${ASSIGNEE.replace('<select', '<select data-toggle="select2" name="milestoneId"')}</div><div id="timeline">${list('old')}</div>`, ['esm/ui/Select2.js', 'esm/service/issue.View.js'], async ([mid, last]) => {
        new yona.issue.View({ issueId: 1, urls: { massUpdate: '/save', timeline: '/t' } }); await tick(); const read = async (value, html) => { $('#assignee').val(value).trigger('change'); await tick(); await requests.at(-1).reply(200, {}); await requests.at(-1).reply(200, html); };
        await read('b', mid); await read('c', last); await tick(900); return [$('#timeline p').text(), document.querySelector('#timeline .timeline-list').parentElement.style.height];
      }, ['<p>mid</p>', `<p>${last}</p>`]);
      assert.deepEqual(r, [want, ''], last);
    }
  } },
  { name: '저장 순서: 앞 요청이 끝난 뒤에 다음 요청을 보내고, 마지막으로 고른 것이 실패했을 때만 서버에 저장된 값으로 되돌린다', run: async () => {
    for (const [first, second, shown] of SAVE_CASES) {
      const r = await inPage('', [], async ([first, second]) => {
        let value = 'a'; const save = yona.util.saveInOrder((key, saved) => { value = saved; });
        const choose = (next) => { const before = value; value = next; return save([{ key: 'k', value: next, before }], () => yona.http.post('/' + next)).then(() => 'ok', (f) => f.status); };
        const results = [choose('b'), choose('c')]; const together = requests.length; await requests[0].reply(first); await requests[1].reply(second);
        return { together, value, results: await Promise.all(results), urls: requests.map((q) => q.url) };
      }, [first, second]);
      assert.deepEqual(r, { together: 1, value: shown, results: [first === 200 ? 'ok' : 500, second === 200 ? 'ok' : 500], urls: ['/b', '/c'] }, `${first} ${second}`);
    }
  } },
  { name: '담당자와 마일스톤: 요청이 겹쳐도 실패하면 서버에 저장된 값으로 되돌리고, 뒤의 선택이 저장되면 그대로 둔다(이슈, 정보창, 풀 리퀘스트)', run: async () => {
    const screens = [
      [ASSIGNEE, 'esm/service/issue.Assginee.js', () => { yonaAssgineeModule('/find', '/save', 'm'); return { sel: '#assignee', choose: (v) => { $('#assignee').trigger($.Event('select2:selecting', { params: { args: { data: { id: v } } } })).val(v); }, body: { assignee: { name: 'x' } } }; }],
      [`<div class="issue-info">${ASSIGNEE.replace('<select', '<select data-toggle="select2" name="milestoneId"')}</div><div id="timeline"><div class="timeline-list"></div></div>`, 'esm/service/issue.View.js',
        () => { new yona.issue.View({ issueId: 1, urls: { massUpdate: '/save', timeline: '/t' } }); return { sel: '#assignee', choose: (v) => $('#assignee').val(v).trigger('change'), body: {} }; }],
      [`<div id="pr-meta" data-assignees-url="/save" data-timeline-url="/t"></div>${ASSIGNEE}`, 'esm/service/pullrequest.Meta.js', () => ({ sel: '#assignee', choose: (v) => $('#assignee').val(v).trigger('change'), body: { assignee: { name: 'x' } } })],
    ];
    for (const [html, file, start] of screens) for (const [first, second, shown] of SAVE_CASES) {
      const r = await inPage(html, ['esm/ui/Select2.js', 'esm/service/pullrequest.Timeline.js', file], async ([start, first, second]) => {
        const screen = (0, eval)('(' + start + ')')(); await tick(); const saves = () => requests.filter((q) => q.url === '/save');
        screen.choose('b'); screen.choose('c'); const together = saves().length; await saves()[0].reply(first, screen.body); await saves()[1].reply(second, screen.body);
        return { together, value: $(screen.sel).val(), sent: saves().map((q) => /["=]b\b/.test(q.body) ? 'b' : 'c') };
      }, [String(start), first, second]);
      assert.deepEqual(r, { together: 1, value: shown, sent: ['b', 'c'] }, `${file} ${first} ${second}`);
    }
  } },
  { name: '담당자와 공유자: 화면을 열 때 물어본 사용자 정보가 늦게 와도 그 사이에 바꾼 선택을 덮지 않는다', run: async () => {
    const r = await inPage(ASSIGNEE + '<select id="issueSharer" multiple><option value="a" selected>a</option><option value="b" selected>b</option></select>', ['esm/ui/Select2.js', 'esm/service/issue.Assginee.js', 'esm/service/issue.Sharer.js'], async () => {
      yonaAssgineeModule('/find', '/save', 'm'); yonaIssueSharerModule('/ids', '/s', '/share', 'm');
      $('#assignee').val('b'); $('#issueSharer').val(['b']);
      await requests.find((q) => q.url.startsWith('/find')).reply(200, [{ loginId: 'a', name: 'A' }]); await requests.find((q) => q.url.startsWith('/ids')).reply(200, [{ loginId: 'a', name: 'A' }, { loginId: 'b', name: 'B' }]);
      return [$('#assignee').val(), $('#issueSharer').val(), $('#issueSharer option[value=b]').text()];
    });
    assert.deepEqual(r, ['b', ['b'], 'B']);
  } },
  { name: '공유자와 라벨: 더한 것을 바로 뺄 때 둘 다 실패하면 저장된 적 없는 항목이 되살아나지 않는다(이슈, 정보창, 풀 리퀘스트)', run: async () => {
    const labels = '<select id="labelIds" name="labelIds" data-toggle="select2" multiple><option value="1">1</option><option value="2" selected>2</option></select>';
    const screens = [
      [labels.replace('id="labelIds"', 'id="issueSharer"'), 'esm/service/issue.Sharer.js', '#issueSharer', () => { yonaIssueSharerModule('/ids', '/s', '/save', 'm'); }],
      [`<div class="issue-info">${labels}</div><div id="timeline"><div class="timeline-list"></div></div>`, 'esm/service/issue.View.js', '#labelIds', () => { new yona.issue.View({ issueId: 1, urls: { massUpdate: '/save', timeline: '/t' } }); }],
      [`<div id="pr-meta" data-labels-url="/save" data-timeline-url="/t"></div>${labels}`, 'esm/service/pullrequest.Meta.js', '#labelIds', () => {}],
    ];
    for (const [html, file, sel, start] of screens) for (const [first, second, shown] of [[500, 500, ['2']], [200, 500, ['1', '2']], [500, 200, ['2']], [200, 200, ['2']]]) {
      const r = await inPage(html, ['esm/ui/Select2.js', 'esm/service/pullrequest.Timeline.js', file], async ([sel, start, first, second]) => {
        (0, eval)('(' + start + ')')(); await tick(); const saves = () => requests.filter((q) => q.url === '/save'); const $s = $(sel);
        const pick = (id, on) => { $s.trigger($.Event(on ? 'select2:selecting' : 'select2:unselecting', { params: { args: { data: { id, loginId: id } } } })); $s.find(`option[value=${id}]`).prop('selected', on); $s.trigger('change'); };
        pick('1', true); pick('1', false); const together = saves().length; await saves()[0].reply(first, { action: 'x', sharer: 'y' }); await saves()[1].reply(second, { action: 'x', sharer: 'y' });
        return { together, value: $s.val() };
      }, [sel, String(start), first, second]);
      assert.deepEqual(r, { together: 1, value: shown }, `${file} ${first} ${second}`);
    }
  } },
  { name: '게시글 라벨: 고른 순서대로 저장하고, 실패하면 알린 뒤 저장된 라벨로 되돌린다', run: async () => {
    const script = { content: `$(function () { ${templateSnippet('board/view.html', "var $boardLabels", '// detect comment which')} });` };
    for (const [first, second, shown] of [[500, 200, ['1', '2']], [200, 500, ['1']], [500, 500, []]]) {
      const r = await inPage('<div class="board-labels"><select multiple><option>1</option><option>2</option></select></div>', [script], async ([first, second]) => {
        await tick(); const $s = $('select'); $s.val(['1']).trigger('change'); $s.val(['1', '2']).trigger('change'); const together = requests.length;
        await requests[0].reply(first); await requests[1].reply(second); return { together, value: $s.val(), notes: notes.length };
      }, [first, second]);
      assert.deepEqual(r, { together: 1, value: shown, notes: [first, second].filter((s) => s === 500).length }, `${first} ${second}`);
    }
  } },
  { name: '체크리스트: 이어 누른 상자는 앞의 저장이 끝난 원문을 기준으로 보내고, 실패하면 그 상자만 저장된 상태로 되돌린다', run: async () => {
    const html = `<div><form action="/patch"><textarea>- [ ] one\n- [ ] two</textarea></form></div><div id="b"><div class="tasklist"></div><div class="markdown-wrap" data-allowed-update="true"><ul><li><input type="checkbox"><span>one</span></li><li><input type="checkbox"><span>two</span></li></ul></div></div>`;
    for (const [first, second, boxes, text, original] of [[500, 200, [false, true], '- [ ] one\n- [x] two', '- [ ] one\n- [ ] two'], [200, 500, [true, false], '- [x] one\n- [ ] two', '- [x] one\n- [ ] two'], [500, 500, [false, false], '- [ ] one\n- [ ] two', '- [ ] one\n- [ ] two'], [200, 200, [true, true], '- [x] one\n- [x] two', '- [x] one\n- [ ] two']]) {
      const r = await inPage(html, ['lib/marked.js', 'lib/marked-yona.js', 'esm/Tasklist.js'], async ([first, second]) => {
        await tick(); const boxes = Array.from(document.querySelectorAll('input')); boxes[0].click(); boxes[1].click(); const together = requests.length;
        await requests[0].reply(first); await requests[1].reply(second);
        return { together, boxes: boxes.map((b) => b.checked), text: $('textarea').val(), original: JSON.parse(requests[1].body).original };
      }, [first, second]);
      assert.deepEqual(r, { together: 1, boxes, text, original }, `${first} ${second}`);
    }
  } },
  { name: '체크리스트: 같은 상자를 켰다가 끌 때 둘 다 실패하면 처음 상태로, 앞만 저장되면 켜진 상태로 남는다', run: async () => {
    const html = `<div><form action="/patch"><textarea>- [ ] one</textarea></form></div><div id="b"><div class="tasklist"></div><div class="markdown-wrap" data-allowed-update="true"><ul><li><input type="checkbox"><span>one</span></li></ul></div></div>`;
    for (const [first, second, checked] of [[500, 500, false], [200, 500, true]]) {
      const r = await inPage(html, ['lib/marked.js', 'lib/marked-yona.js', 'esm/Tasklist.js'], async ([first, second]) => {
        await tick(); const box = document.querySelector('input'); box.click(); box.click(); await requests[0].reply(first); await requests[1].reply(second); return [box.checked, $('textarea').val()];
      }, [first, second]);
      assert.deepEqual(r, [checked, checked ? '- [x] one' : '- [ ] one'], `${first} ${second}`);
    }
  } },
  { name: '이슈 가중치: 이어 누르면 차례로 보내 마지막 값이 보인다', run: async () => {
    const script = { content: `$(function () { ${templateSnippet('issue/view.html', 'var changeWeight', '$(".index-comment")')} });` };
    const r = await inPage('<button id="upvote-issue-weight"></button><button id="down-vote-issue-weight"></button><b class="weight-number">5</b>', [script], async () => {
      await tick(); $('#upvote-issue-weight').trigger('click'); $('#down-vote-issue-weight').trigger('click'); const together = requests.length; await requests[0].reply(200, { weight: 6 }); const between = $('.weight-number').text(); await requests[1].reply(200, { weight: 5 }); return [together, between, $('.weight-number').text()];
    });
    assert.deepEqual(r, [1, '6', '5']);
    const failed = await inPage('<button id="upvote-issue-weight"></button><b class="weight-number">5</b>', [script], async () => { await tick(); $('#upvote-issue-weight').trigger('click'); await requests[0].reply(500); return [notes.length, $('.weight-number').text()]; });
    assert.deepEqual(failed, [1, '5'], '저장하지 못하면 알린다');
  } },
  { name: '회원 가입: 중복 확인의 응답은 물어본 값이 아직 입력란에 있을 때만 쓴다(두 응답 순서)', run: async () => {
    for (const order of [[0, 1], [1, 0]]) for (const [answers, shown] of [[[true, false], null], [[false, true], 'validation.duplicated']]) {
      const r = await inPage('<form name="signup"><input id="loginId" name="loginId"><input id="email"><input id="password"><input id="retypedPassword"></form>', [
        { content: 'window.popover = null; $yona.showPopover = function (el, o) { popover = o.content; }; $yona.hidePopover = function () { popover = null; }; yona.ui = { FormValidator: function () { this.registerCallback = this.setMessage = function () {}; } };' }, 'esm/service/user.SignUp.js'], async ([order, answers]) => {
        new yona.user.SignUp({ sLogindIdCheckUrl: '/id/', sEmailCheckUrl: '/email/' }); $('#loginId').val('kim').trigger('focusout'); $('#loginId').val('kim2').trigger('focusout');
        for (const i of order) await requests[i].reply(200, { isExist: answers[i] }); return popover;
      }, [order, answers]);
      assert.equal(r, shown, `${order} ${answers}`);
    }
  } },
  { name: '자동 완성: 기다리는 동안 고르거나 Esc로 닫거나 입력란의 값이 바뀌면 늦게 온 후보로 목록을 다시 열지 않는다', run: async () => {
    for (const how of ['Enter', 'Escape', 'closed Escape', 'cleared']) {
      const page = await open('<input id="i">', ['esm/ui/Typeahead.js']);
      await page.evaluate(() => { window.late = []; new yona.ui.Typeahead('#i', { htData: { minLength: 1, source: (q, process) => { late.push(process); } } }); });
      await page.focus('#i'); await page.keyboard.type('a');
      if (how !== 'closed Escape') await page.evaluate(() => late[0](['ab', 'abc']));
      await page.keyboard.type('b');
      if (how === 'cleared') await page.evaluate(() => { document.getElementById('i').value = ''; }); else await page.keyboard.press(how.split(' ').pop());
      if (how === 'cleared') await page.evaluate(() => { document.querySelector('ul.typeahead').style.display = 'none'; });
      await page.evaluate(() => late[1](['ab', 'abc'])); const shown = await page.evaluate(() => { const m = document.querySelector('ul.typeahead'); return !!m && m.style.display !== 'none'; });
      assert.deepEqual(page.errors, []); await page.close(); assert.equal(shown, false, how);
    }
  } },
  { name: '구성원 후보: 새 검색의 응답이 와도 화면에 남아 있는 앞 후보를 고를 수 있다(프로젝트, 조직)', run: async () => {
    for (const kind of ['project', 'organization']) {
      const r = await inPage('<input id="loginId"><ul class="members"></ul>', [{ content: 'yona.ui = { Typeahead: function (el, o) { window.data = o.htData; } };' }, `esm/service/${kind}.Member.js`], async (kind) => {
        new yona[kind].Member({ sActionURL: '/users' }); data.source('a', () => {}); await requests[0].reply(200, [{ info: 'Alice', loginId: 'alice' }], { 'Content-Range': 'items 1/9' });
        data.source('ab', () => {}); await requests[1].reply(200, [{ info: 'Abel', loginId: 'abel' }], { 'Content-Range': 'items 1/9' }); return [data.updater('Alice'), data.updater('Abel')];
      }, kind);
      assert.deepEqual(r, ['alice', 'abel'], kind);
    }
  } },
  { name: '멘션: 후보를 기다리는 동안 다른 기호나 질의로 바꾸면 마지막 질의의 후보만 보인다', run: async () => {
    const page = await open('<textarea id="t"></textarea>', ['esm/Mention.js']);
    const r = await page.evaluate(async () => {
      yona.Mention({ target: '#t', url: '/m' }); const box = document.querySelector('text-expander'), t = document.getElementById('t'); const answers = [];
      const ask = (key, text) => { t.value = key + text; t.setSelectionRange(t.value.length, t.value.length); box.dispatchEvent(new CustomEvent('text-expander-change', { detail: { key, text, provide: (p) => { const n = answers.push(null) - 1; p.then((m) => { answers[n] = m.matched ? m.fragment.textContent.trim() : ''; window.shown = answers[n]; }); } } })); };
      const issue = (n) => ({ result: [{ issueNo: n, title: 't' + n }] });
      ask('#', '1'); ask('#', '12'); await requests[0].reply(200, issue('1')); ask('#', '123'); await requests[2].reply(200, issue('123')); await requests[1].reply(200, issue('12')); const sameKey = shown;
      ask('#', '7'); ask(':', 'beer'); await tick(); await requests[3].reply(200, issue('7')); const otherKey = shown;
      ask('#', '8'); ask('#', 'x'.repeat(21)); await requests[4].reply(200, issue('8')); return { sameKey, otherKey, tooLong: shown };
    });
    assert.deepEqual(page.errors, []); await page.close(); assert.equal(r.sameKey, '#123 t123'); assert.match(r.otherKey, /beer/); assert.equal(r.tooLong, '');
  } },
  { name: '코드 목록: 폴더를 여는 동안 다른 폴더를 누르면 늦게 온 앞 폴더가 지금 폴더의 목록을 끊지 않는다(두 응답 순서)', run: async () => {
    for (const order of ['a first', 'c first']) {
      const page = await open(CODE_HTML, ['lib/xss.js', 'esm/service/code.Browser.js']);
      const r = await page.evaluate(async (order) => {
        new yona.code.Browser({ sProjectName: 'p', sMetaInfoURL: '/m', sBasePathURL: '/b', sInitialPath: '' }); await tick();
        const go = async (h) => { history.replaceState(null, '', '#' + h); $(window).trigger('hashchange'); await tick(); }; const of = (p) => requests.find((q) => q.url.endsWith(p)); const files = (n) => ({ data: { [n]: { type: 'folder' } } });
        await go('a'); await go('c/d'); if (order === 'a first') { await of('/a').reply(200, files('x')); if (of('/c/d')) { await of('/c/d').reply(200, files('e')); of('/c/d').done = true; } await of('/c').reply(200, files('d')); } else { await of('/c').reply(200, files('d')); await of('/a').reply(200, files('x')); }
        if (of('/c/d') && !of('/c/d').done) await of('/c/d').reply(200, files('e'));
        return { asked: requests.map((q) => q.url.split('/').slice(2).join('/')).sort(), lists: $('.list-wrap').map((i, e) => e.getAttribute('data-listPath') + ':' + e.style.display).get().sort(), bar: NProgress.bar };
      }, order);
      assert.deepEqual(page.errors, []); await page.close(); assert.deepEqual(r.asked.length, 3, order); assert.deepEqual(r.lists, ['a:block', 'c/d:block', 'c:block'], order); assert.equal(r.bar, false);
    }
  } },
  { name: '타임라인: 다시 읽기가 겹치면 나중에 보낸 요청의 내용이 남는다(풀 리퀘스트의 타임라인과 리뷰 영역)', run: async () => {
    const r = await inPage('<ul id="comments"></ul>', ['esm/service/pullrequest.Timeline.js'], async () => { const go = yona.pullrequest.Timeline.refreshTimeline; go('/t'); go('/t'); await requests[1].reply(200, '<li>new</li>'); await requests[0].reply(200, '<li>old</li>'); return $('#comments').text(); });
    assert.equal(r, 'new');
    const area = (t) => `<div id="review-area"><b>${t}</b><button class="review-cancel" data-url="/x${t}"></button><button class="review-cancel two" data-url="/y${t}"></button></div>`;
    const reviews = await inPage(area(0), ['esm/service/pullrequest.Timeline.js', 'esm/service/pullrequest.Reviewers.js'], async (areas) => {
      await tick(); $('.review-cancel').trigger('click'); await requests[0].reply(200, {}); await requests[1].reply(200, {}); const reads = requests.slice(2); await reads[1].reply(200, areas[1]); await reads[0].reply(200, areas[0]); return $('#review-area b').text();
    }, [area('old'), area('new')]);
    assert.equal(reviews, 'new');
  } },
  { name: '변경 감지: 응답이 간격보다 늦어도 다음 확인을 겹쳐 보내지 않는다', run: async () => {
    const r = await inPage('<input id="numOfComments" value="3"><input id="issueBodyChecksum" value="x">', [{ content: 'yona.ui = { Favicon: function () { this.badge = function () {}; } };' }, 'esm/service/detectChange.js'], async () => {
      const real = window.setTimeout; const queue = []; window.setTimeout = (f, ms) => (ms >= 3000 ? queue.push(f) : real(f, ms)); detectPageChange('/d'); queue.shift()(); queue.shift()(); const together = requests.length;
      await requests[0].reply(200, { numOfComments: 4, issueBodyChanged: true, issueBodyChecksum: 'y' }); queue.shift()(); return [together, requests.length, notes.length];
    });
    assert.deepEqual(r, [1, 2, 2]);
  } },
  { name: '풀 리퀘스트 작성: 브랜치를 바꾸고 결과를 기다리는 동안에는 앞 브랜치의 결과로 제출하지 않고, 브랜치를 비우면 진행 표시를 끝낸다', run: async () => {
    const html = '<form class="nm"><input id="title" value="t"><textarea data-editor-mode="content-body"></textarea><select id="p"><option value="1">p</option></select><input id="fb" value="f"><input id="tb" value="m"></form><div id="status"></div><div id="__commits"></div>';
    const r = await inPage(html, ['esm/service/git.Write.js'], async () => {
      new yona.git.Write({ mergeResultURL: '/mr', fromProject: $('#p'), toProject: $('#p'), fromBranch: $('#fb'), toBranch: $('#tb'), state: 'OPEN' }); await requests[0].reply(200, '<div id="mergeResult" data-conflict="false" data-commits="2" data-pullrequest-title="t"></div>');
      let sent = 0; $('form').on('submit', (e) => { if (!e.isDefaultPrevented()) sent++; e.preventDefault(); }); $('#fb').val('g').trigger('change'); $('form').trigger('submit'); const alerted = alerts.slice(); $('#fb').val('').trigger('change'); return [sent, alerted, NProgress.bar];
    });
    assert.deepEqual(r, [0, ['pullRequest.is.merging'], false]);
  } },
  { name: '즐겨찾기: 별을 두 번 눌러도 한 번만 바꾸고, 앞서 읽던 목록이 늦게 와도 바꾼 별을 되돌리지 않는다', run: async () => {
    const r = await inPage('<nav class="gnb-usermenu-dropdown"><button data-shell-switcher></button></nav><div id="mySidenav" style="width:0"><div class="project-list"><span class="star-project" data-project-id="7"><i></i></span></div></div>', [
      { content: 'window.UsermenuUrl = "/um"; window.UsermenuToggleFavoriteProjectUrl = "/fp/"; window.UsermenuGetFoveriteProjectsUrl = "/list";' }, 'esm/Usermenu.js'], async () => {
      await tick(); await requests[0].reply(200, ''); $('[data-shell-switcher]').trigger('click'); const list = requests.at(-1); const star = $('.star-project'); star.trigger('click'); star.trigger('click'); const posts = requests.filter((q) => q.method === 'POST');
      await posts[0].reply(200, { favored: true }); await list.reply(200, { projectIds: [] }); return [posts.length, star.find('i').hasClass('starred')];
    });
    assert.deepEqual(r, [1, true]);
  } },
  { name: '알림 스위치: 저장하는 동안 잠가 서버의 뒤집기 요청이 겹치지 않게 하고, 실패하면 되돌린다', run: async () => {
    const r = await inPage('<form id="frmPassword"></form><input type="checkbox" class="notiUpdate" data-href="/noti">', [{ content: 'yona.Files.attach = function () {}; yona.ui = { FormValidator: function () { this.setMessage = this.validate = function () {}; } }; $yona.showTab = function () {};' }, 'esm/service/user.Setting.js'], async () => {
      new yona.user.Setting({}); await tick(); const box = document.querySelector('.notiUpdate'); box.click(); box.click(); const together = requests.length, checked = box.checked; await requests[0].reply(500); return [together, checked, box.checked, box.disabled];
    });
    assert.deepEqual(r, [1, true, false, false]);
  } },
  { name: '두 번 누르기: 응답을 기다리는 동안 다시 눌러도 요청은 한 번만 가고, 실패하면 다시 보낼 수 있다', run: async () => {
    const watch = '<button href="/w" id="watch-button" class="watchBtn">w</button><div class="diff-wrap"><div id="commit"></div><div class="diff-body"></div></div>';
    const labels = '<form id="f" action="/l"><input name="category" value="Bug"><input name="name" value="n"><input name="color" value="#ff0000"><button>add</button></form><div id="list"><div class="category-wrap" data-category-name="Bug"><button id="del" data-delete-uri="/l/1" data-category-name="Bug"></button></div></div><div id="ecat"><input name="name"><select name="isExclusive"><option>true</option></select><button class="btnSubmit"></button></div><div id="elab"><select name="category.id"><option value="9">Bug</option></select><input name="name" value="k"><input name="color" value="#ff0000"><button class="btnSubmit"></button></div>';
    const labelScripts = [{ content: '$yona.confirm = function (m, f) { f({ nButtonIndex: 1 }); }; $.fn.select2 = function (c) { return c === "data" ? [{ text: "Bug" }] : this; }; yona.ui = { Typeahead: function () {} };' }, 'esm/service/issue.LabelEditor.js'];
    const startLabels = () => new yona.issue.LabelEditor({ list: '#list', form: '#f', editCategoryForm: '#ecat', editLabelForm: '#elab' });
    const webAuthn = { content: 'window.YonaWebAuthn = { supported: function () { return true; } };' };
    const inline = (file, from, to) => ({ content: `$(function () { ${templateSnippet(file, from, to)} });` });
    const screens = [
      ['게시글 관심', watch, ['esm/service/board.View.js'], () => new yona.board.View({ sWatchUrl: '/w', sUnwatchUrl: '/u' }), '#watch-button'],
      ['풀 리퀘스트 관심', watch, ['esm/service/git.View.js'], () => new yona.git.View({ sWatchUrl: '/w', sUnwatchUrl: '/u' }), '#watch-button'],
      ['커밋 관심', watch, ['esm/service/code.Diff.js'], () => new yona.code.Diff({ sWatchUrl: '/w', sUnwatchUrl: '/u', sCodeURL: '/c' }), '#watch-button'],
      ['SVN 커밋 관심', watch, ['esm/service/code.SvnDiff.js'], () => new yona.code.SvnDiff({ sWatchUrl: '/w', sUnwatchUrl: '/u', sCodeURL: '/c' }), '#watch-button'],
      ['프로젝트 관심', watch, ['esm/service/project.Global.js'], () => new yona.project.Global({}), '.watchBtn'],
      ['프로젝트 가입', '<a id="enrollBtn" href="/e"></a>', ['esm/service/project.Global.js'], () => new yona.project.Global({}), '#enrollBtn'],
      ['조직 가입', '<a id="enrollBtn" href="/e"></a>', ['esm/service/organization.Global.js'], () => new yona.organization.Global({}), '#enrollBtn'],
      ['사용자 화면의 프로젝트 관심', watch, ['esm/service/user.View.js'], () => new yona.user.View({}), '.watchBtn'],
      ['이슈 관심', '<button id="watch-button"></button>', ['esm/service/issue.View.js'], () => new yona.issue.View({ urls: { watch: '/w', unwatch: '/u' } }), '#watch-button'],
      ['댓글 추천', '<div id="timeline"><button id="v" data-request-type="comment-vote" data-request-uri="/v"></button></div>', ['esm/service/issue.View.js'], () => new yona.issue.View({ urls: {} }), '#v'],
      ['다음 상태', '<form id="comment-form"><textarea data-editor-mode="comment-body"></textarea></form><button id="dynamic-comment-btn"></button>', ['esm/service/issue.View.js'], () => new yona.issue.View({ nextState: 'closed', urls: { nextState: '/n' } }), '#dynamic-comment-btn'],
      ['조직 탈퇴', '<a id="groupLeaveBtn" data-href="/l"></a><button id="leaveBtn"></button><div id="alertLeave"></div>', ['esm/service/organization.View.js'], () => new yona.organization.View({}), '#leaveBtn'],
      ['프로젝트 탈퇴', '<a id="projectLeaveBtn" data-href="/l"></a><button id="leaveBtn"></button><div id="alertLeave"></div>', ['esm/service/project.Home.js'], () => { new yona.project.Home({}); $('#projectLeaveBtn').trigger('click'); }, '#leaveBtn'],
      ['프로젝트 설명', '<div class="project-page-wrap"><input id="project-description-input"><button id="descriptionSaveBtn"></button></div>', ['esm/service/project.Home.js'], () => new yona.project.Home({ sURLProject: '/p' }), '#descriptionSaveBtn'],
      ['조직 구성원 삭제', '<div class="members"><a id="d" data-action="delete" data-href="/m"></a></div><button id="deleteBtn"></button><div id="alertDeletion"></div>', [{ content: 'yona.ui = { Typeahead: function () {} };' }, 'esm/service/organization.Member.js'], () => { new yona.organization.Member({}); $('#d').trigger('click'); }, '#deleteBtn'],
      ['프로젝트 구성원 추가', '<form id="addNewMember" action="/m"><input id="loginId"><button id="s"></button></form>', [{ content: 'yona.ui = { Typeahead: function () {} };' }, 'esm/service/project.Member.js'], () => new yona.project.Member({}), '#s'],
      ['리뷰 요청 취소', '<div id="review-area"><button class="review-cancel" data-url="/x"></button></div>', ['esm/service/pullrequest.Timeline.js', 'esm/service/pullrequest.Reviewers.js'], () => {}, '.review-cancel'],
      ['리뷰 댓글 저장', '<ul><li class="comment"><button class="comment-edit" data-url="/c"></button><div class="comment-body"></div><textarea class="comment-raw">x</textarea></li></ul>', ['esm/service/review.CommentEdit.js'], () => { $('.comment-edit').trigger('click'); }, '.comment-edit-save'],
      ['요청 단추', '<button id="r" data-request-method="post" data-request-uri="/r"></button>', ['esm/Request.js'], () => { yona.Request.bind(document); }, '#r'],
      ['댓글 삭제 확인', '<div id="comments"><a id="o" data-toggle="comment-delete" data-request-uri="/c/1"></a></div><div id="comment-delete-modal"></div><button id="comment-delete-confirm"></button>', ['esm/Request.js', 'esm/Comment.js'], () => { yona.Comment.init(); $('#o').trigger('click'); }, '#comment-delete-confirm'],
      ['라벨 추가', labels, labelScripts, startLabels, '#f button'],
      ['라벨 삭제', labels, labelScripts, startLabels, '#del'],
      ['분류 수정', labels, labelScripts, startLabels, '#ecat .btnSubmit'],
      ['라벨 수정', labels, labelScripts, startLabels, '#elab .btnSubmit'],
      ['로그인의 보안 키', '<div id="loginDialog"><form><div class="security-key-step"><button type="button" class="security-key-use" data-options-uri="/o"></button></div></form></div>', [{ content: '$.fn.effect = function () { return this; };' }, 'esm/LoginDialog.js'], () => {}, '.security-key-use'],
      ['보안 키 등록', '<button id="security-key-add"></button><p id="security-key-error"></p>', [webAuthn, inline('user/edit-two-factor-key.html', 'function showError', '    });\n</script>')], () => {}, '#security-key-add'],
      ['두 단계 로그인의 보안 키', '<div id="security-key-login"><button id="security-key-use"></button></div><p id="security-key-error"></p>', [webAuthn, inline('user/login-two-factor.html', 'if (!window.YonaWebAuthn', '    });\n</script>')], () => {}, '#security-key-use'],
      ['이전 화면의 프로젝트 별', '<div class="project-list"><b class="star-project"></b></div><div class="org-list"><b class="star-org"></b></div>', [inline('layout/migration-layout.html', '$(".project-list > .star-project")', '// This method')], () => {}, '.star-project'],
      ['이전 화면의 조직 별', '<div class="project-list"><b class="star-project"></b></div><div class="org-list"><b class="star-org"></b></div>', [inline('layout/migration-layout.html', '$(".project-list > .star-project")', '// This method')], () => {}, '.star-org'],
      ['이슈 별', '<b class="favorite-issue" data-issue-id="5"></b><div class="org-list"><b class="star-org" data-organization-id="1"></b></div>', [{ content: 'window.UsermenuToggleFavoriteIssueUrl = "/i/";' }, 'esm/Usermenu.js'], () => {}, '.favorite-issue'],
      ['조직 별', '<div class="org-list"><b class="star-org" data-organization-id="1"></b></div>', [{ content: 'window.UsermenuToggleFoveriteOrganizationUrl = "/o/";' }, 'esm/Usermenu.js'], () => {}, '.star-org'],
      ['로그인', '<div id="loginDialog"><form action="/login"><input name="loginIdOrEmail"><button id="s"></button></form></div>', [{ content: '$.fn.effect = function () { return this; };' }, 'esm/LoginDialog.js'], () => {}, '#s'],
      ['첫 화면 지정', '<button id="setDefaultLoginPage" data-url="/x"></button>', [inline('issue/my-list.html', 'var $setDefaultLoginPage', '/// label text')], () => {}, '#setDefaultLoginPage'],
      ['첫 화면 지정(알림)', '<button id="setDefaultLoginPage" data-url="/x"></button>', [{ content: 'bootstrap.Popover = bootstrap.Modal;' }, { content: `$(function () { ${templateSnippet('index/notifications.html', 'var $setDefaultLoginPage', '        });\n    </script>').replace(/\[\[@\{[^\]]*\]\]/g, '""')} });` }], () => {}, '#setDefaultLoginPage'],
    ];
    screens[screens.findIndex((s) => s[0] === '첫 화면 지정')][2][0].content = screens.find((s) => s[0] === '첫 화면 지정')[2][0].content.replace(/\[\[@\{[^\]]*\]\]/g, '""');
    const failures = [];
    for (const [label, html, scripts, start, button] of screens) {
      const page = await open(html, scripts); await page.waitForTimeout(20);
      const r = await page.evaluate(async ([start, button]) => {
        (0, eval)('(' + start + ')')(); await tick(); requests.length = 0; const seen = requests; const press = () => document.querySelector(button).click(); press(); press(); await tick(); const twice = requests.length; if (seen[0]) await seen[0].reply(500, {}); press(); await tick(); return [twice, seen.length];
      }, [String(start), button]).catch((e) => String(e.message).split('\n')[0]);
      if (page.errors.length || String(r) !== '1,2') failures.push(`${label}: ${r} ${page.errors}`);
      await page.close();
    }
    assert.deepEqual(failures, []);
  } },
  { name: '확인 창: 닫히는 동안 단추를 다시 눌러도 처리기는 한 번만 부르고, 다시 열면 또 부른다', run: async () => {
    const r = await inPage('<div id="d"><p class="msg"></p><p class="desc"></p><div class="buttons"></div></div>', [{ content: 'bootstrap.Modal = function (el) { document.body.appendChild(el); }; bootstrap.Modal.getOrCreateInstance = function () { return { show: function () {}, hide: function () {} }; };' }, 'esm/ui/Dialog.js'], () => {
      const dialog = new yona.ui.Dialog('#d'); let calls = 0; const show = (keep) => dialog.show('m', '', { aButtonLabels: ['no', 'yes'], fOnClickButton: () => { calls++; return !keep; } }); const press = () => $('.buttons button:last').trigger('click');
      show(); press(); press(); const once = calls; show(true); press(); press(); return [once, calls];
    });
    assert.deepEqual(r, [1, 3]);
  } },
  { name: '첨부 삭제: 두 번 눌러도 한 번만 지우고 실패 알림이 뜨지 않는다', run: async () => {
    const r = await inPage('<form><div id="u" data-attachments=\'{"attachments":[{"id":3,"name":"a","url":"/files/3","size":1,"mimeType":"text/plain"}]}\'><ul class="attached-files"></ul></div><textarea id="t"></textarea></form>', ['esm/Files.js', 'esm/Attachments.js'], async () => {
      new yona.Attachments({ elContainer: '#u', elTextarea: '#t', sTplFileItem: '<li class="attached-file" data-id="{{fileId}}" data-href="{{fileHref}}" data-name="{{fileName}}" data-mime="{{mimeType}}"><b class="btn-delete">x</b></li>' }); $('.btn-delete').trigger('click'); $('.btn-delete').trigger('click'); const together = requests.length; await requests[0].reply(200); if (requests[1]) await requests[1].reply(404); return [together, $('.attached-file').length, notes];
    });
    assert.deepEqual(r, [1, 0, []]);
  } },
  { name: '프로젝트 설명: 저장하는 동안 고친 글이 있으면 편집을 닫지 않고, 취소했으면 다시 열지 않는다', run: async () => {
    const html = '<div class="project-page-wrap"><div data-toggle="project-description-tab" class="hidden"><span id="project-description"></span></div><div class="project-description-edit" data-toggle="project-description-tab"><input id="project-description-input" value="one"><button id="descriptionSaveBtn"></button><button data-toggle="description-cancel"></button></div></div>';
    for (const [act, editing] of [['none', false], ['type', true], ['cancel', false]]) {
      const r = await inPage(html, ['esm/service/project.Home.js'], async (act) => { new yona.project.Home({ sURLProject: '/p' }); $('#descriptionSaveBtn').trigger('click'); if (act === 'type') $('#project-description-input').val('two'); if (act === 'cancel') $('[data-toggle=description-cancel]').trigger('click'); await requests[0].reply(200, { overview: 'one' }); return [!$('.project-description-edit').hasClass('hidden'), $('#project-description-input').val(), $('#project-description').text()]; }, act);
      assert.deepEqual(r, [editing, act === 'type' ? 'two' : 'one', 'one'], act);
    }
  } },
  { name: '리뷰 댓글: 저장하는 동안에는 입력란과 단추를 잠가 응답이 새로 쓴 글을 지우지 않고, 실패하면 푼다', run: async () => {
    const r = await inPage('<ul><li class="comment"><button class="comment-edit" data-url="/c"></button><div class="comment-body"></div><textarea class="comment-raw">x</textarea></li></ul>', ['esm/service/review.CommentEdit.js'], async () => {
      $('.comment-edit').trigger('click'); $('.comment-edit-save').trigger('click'); const state = () => $('.comment-edit-form').find('textarea, button').get().map((e) => e.disabled); const during = state(); await requests[0].reply(500); return [during, state()];
    });
    assert.deepEqual(r, [[true, true, true], [false, false, false]]);
  } },
  { name: '비밀번호 재설정: 기다리는 동안 다른 사용자를 골라도 새 비밀번호는 요청한 사용자의 것으로 보인다', run: async () => {
    const html = '<div class="user-list-wrap"><a id="a" data-toggle="reset-password" data-href="/r/a" data-login-id="alice"></a><a id="b" data-toggle="reset-password" data-href="/r/b" data-login-id="bob"></a></div><div id="alertDeletionWrap"></div><button id="accountToggleBtn"></button><div id="resetPasswordConfirm"><b id="resetPasswordTarget"></b><button id="resetPasswordGo"></button></div><div id="resetPasswordResult"><b id="resetPasswordResultTarget"></b><code id="resetPasswordValue"></code></div><button id="resetPasswordCopy"></button>';
    const script = { content: `$(function () { ${templateSnippet('site/user-list.html', 'var accountDeleteUrl', 'yona.Pagination.update')} });` };
    const r = await inPage(html, ['esm/Request.js', script], async () => {
      await tick(); $('#a').trigger('click'); document.getElementById('resetPasswordGo').click(); $('#b').trigger('click'); await requests[0].reply(200, { isSuccess: true, newPassword: 'pw' });
      return [$('#resetPasswordResultTarget').text(), $('#resetPasswordValue').text(), $('#resetPasswordTarget').text(), $('#resetPasswordConfirm').hasClass('open'), document.getElementById('resetPasswordGo').disabled];
    });
    assert.deepEqual(r, ['alice', 'pw', 'bob', true, false]);
  } },
  { name: '감사 기록 확인: 두 번 눌러도 확인은 한 번만 하고, 끝나면 다시 누를 수 있다', run: async () => {
    const text = templateSnippet('audit/list.html', '<script th:if="${verifiable}"', '</th:block>'); const script = { content: text.slice(text.indexOf('>') + 1, text.lastIndexOf('</script>')) };
    const r = await inPage('<button class="audit-verify" data-url="/v"></button><p class="audit-verify-result" data-ok="ok {0}" data-failed="failed"></p>', [script], async () => { const press = () => document.querySelector('.audit-verify').click(); press(); press(); const together = requests.length; await requests[0].reply(200, { ok: true, checked: 3 }); const shown = $('.audit-verify-result').text(); press(); return [together, shown, requests.length]; });
    assert.deepEqual(r, [1, 'ok 3', 2]);
  } },
  { name: '프로필 그림: 올리는 동안 다른 그림을 고르면 마지막 그림만 자르기 창에 열고, 자른 그림은 한 번만 올린다', run: async () => {
    const html = '<form id="frmPassword"></form><form id="frmAvatar"><div class="avatar-frm"><input type="file"></div></form><div id="avatarCropWrap"><div class="modal-body"><img></div><button class="btnSubmitCrop"></button></div>';
    const r = await inPage(html, [{ content: 'yona.Files = { on: {}, attach: function (h, n) { this.on[n] = h; }, getUploader: function () {}, uploaded: 0, uploadFile: function () { this.uploaded++; }, deleted: [], deleteFile: function (o) { this.deleted.push(o.sURL); } }; yona.ui = { FormValidator: function () { this.setMessage = this.validate = function () {}; } }; $yona.isImageFile = function () { return true; }; $yona.showTab = function () {};' }, 'esm/service/user.Setting.js'], async () => {
      new yona.user.Setting({}); const on = yona.Files.on.avatarUpload; const res = (n) => ({ id: n, url: 'data:,' + n, mimeType: 'image/png' }); on.beforeUpload({ oFile: {}, nSubmitId: 1 }); on.beforeUpload({ oFile: {}, nSubmitId: 2 });
      on.successUpload({ nSubmitId: 2, oRes: res(2) }); on.successUpload({ nSubmitId: 1, oRes: res(1) }); return [$('#avatarCropWrap .modal-body img').attr('src'), yona.Files.deleted];
    });
    assert.deepEqual(r, ['data:,2', ['data:,1']]);
  } },
  { name: 'htmx: 사이드바와 목록의 이동이 겹치면 앞 요청을 취소해 나중에 고른 화면이 남는다', run: async () => {
    const tag = (file, re) => { const m = fs.readFileSync(path.join(ROOT, 'src/main/resources/templates', file), 'utf8').match(re); assert.ok(m, file); return m[0].replace(/\sth:[\w:-]+="[^"]*"/g, ''); };
    const attr = `(?:[^>"']|"[^"]*"|'[^']*')*`; const list = new RegExp(`<div${attr}\\blist-container\\b${attr}>`);
    const nav = tag('shell/sidebar.html', new RegExp(`<nav${attr}>`)).replace('<nav', '<nav id="shellSidebar" hx-boost="true"');
    const bodyOf = (name) => `<header class="gnb-outer"></header><div class="shell">${nav}<a id="one" href="/one">1</a><a id="two" href="/two">2</a></nav><div class="shell-main"><i data-swap-safe></i><h1>${name}</h1>${tag('issue/partial-list-wrap.html', list)}<form id="search" hx-get="/list" action="/list"><button id="go"></button></form><b>${name}</b></div></div></div>`;
    for (const [first, second, shown] of [['#one', '#two', 'two'], ['#go', '#two', 'two'], ['#one', '#go', 'list']]) {
      const context = await (await launch()).newContext(); const page = await context.newPage(); page.setDefaultTimeout(4000); const held = [];
      await context.route('http://yona.test/**', async (route) => {
        const url = new URL(route.request().url()); if (url.pathname.startsWith('/js/')) return route.fulfill({ path: path.join(JS, url.pathname.slice(4)), contentType: 'text/javascript' });
        const done = () => route.fulfill({ contentType: 'text/html', body: `<!doctype html><html><head><title>${url.pathname}</title><script src="/js/lib/jquery/jquery-3.7.1.js"></script><script>window.yona = {};</script><script src="/js/lib/htmx.js"></script></head><body>${bodyOf(url.pathname.slice(1))}<script src="/js/common/yona.Htmx.js"></script></body></html>` }).catch(() => {});
        if (route.request().headers()['hx-request']) { held.push(done); return undefined; } return done();
      });
      await page.goto('http://yona.test/start'); await page.click(first); await page.click(second); await page.waitForTimeout(80); assert.equal(held.length, 2, `${first} ${second}: 두 요청이 모두 나가야 한다`);
      await held[1](); await page.waitForTimeout(150); await held[0](); await page.waitForTimeout(150);
      const r = await page.evaluate(() => [document.querySelector('.shell-main b').textContent, location.pathname]); await context.close(); assert.deepEqual(r, [shown, '/' + shown], `${first} ${second}`);
    }
    for (const file of ['issue/partial-list-wrap.html', 'issue/my-partial-search.html', 'organization/issue-list.html', 'pullrequest/partial-search.html', 'user/files.html']) assert.match(tag(file, list), /hx-sync="body:replace"/, file);
  } },
  { name: '첨부 링크: 올리는 동안 쓴 글을 가르지 않고 쓰던 자리를 옮기지 않는다(댓글 수정)', run: async () => {
    const comment = await inPage('<form><div class="textarea-box"><textarea></textarea></div><div class="attachment-files"></div><input type="hidden" class="temporaryUploadFiles"><input type="file" class="file-upload__input"></form>', [{ content: TYPING }, 'esm/CommentAttachmentsUpdate.js'], async () => {
      await tick(); const t = document.querySelector('textarea'); write(t, 'abc'); const files = new DataTransfer(); files.items.add(new File(['x'], 'a.txt')); const input = document.querySelector('.file-upload__input'); input.files = files.files; $(input).trigger('change');
      t.value = 'ab hello world'; t.setSelectionRange(8, 8); await requests[0].reply(200, { id: 1, name: 'a.txt', url: '/f/1', mimeType: 'text/plain', size: 1 }); return marked(t);
    });
    assert.equal(comment, 'ab hello [a.txt](/f/1)| world');
  } },
  { name: '첨부 링크: 올리기가 끝나거나 실패해 임시 링크를 바꿀 때 쓰던 자리를 옮기지 않는다(본문)', run: async () => {
    const body = async (status, text, at) => inPage('<form><div id="u"><ul class="attached-files"></ul></div><textarea id="t"></textarea></form>', [{ content: TYPING }, 'esm/Files.js', 'esm/Attachments.js'], async ([status, text, at]) => {
      const sent = []; window.XMLHttpRequest = function () { const x = this; sent.push(x); x.upload = { addEventListener() {} }; x.on = {}; x.open = x.setRequestHeader = x.send = () => {}; x.addEventListener = (k, f) => { x.on[k] = f; }; x.getResponseHeader = () => 'application/json'; };
      yona.Files.init({ sUploadURL: '/up' }); new yona.Attachments({ elContainer: '#u', elTextarea: '#t', sUploaderId: 'ns', sTplFileItem: '<li class="attached-file"><div class="progress"><div class="bar"></div></div></li>' });
      const t = document.getElementById('t'); let id; yona.Files.attach('beforeUpload', (d) => { id = d.nSubmitId; }, 'ns'); yona.Files.uploadFile(new File(['x'], 'a.txt'), 'ns'); t.value = text.replace('@', '<!--_' + id + '_-->'); const pos = at < 0 ? t.value.length + at + 1 : at; t.setSelectionRange(pos, pos);
      Object.assign(sent[0], { status, statusText: 'x', responseText: JSON.stringify({ id: 3, name: 'a', url: '/f/3', mimeType: 'text/plain', size: 1 }) }).on.load(); return marked(t);
    }, [status, text, at]);
    assert.equal(await body(200, '앞글 @ 뒤', 2), '앞글| [a](/f/3)  뒤', '커서 뒤의 링크만 바뀌었다'); assert.equal(await body(200, '앞 @ 뒤', -1), '앞 [a](/f/3)  뒤|'); assert.equal(await body(200, '글을 쓴다', 2), '글을| 쓴다', '임시 링크가 없다'); assert.equal(await body(500, '앞글 @ 뒤', 2), '앞글|  뒤', '실패해 임시 링크를 지웠다');
  } },
  { name: '리뷰 요청: 실패하면 선택 상자를 비워 같은 사람을 다시 고를 수 있고, 그 사이 다른 사람을 골랐으면 그대로 둔다', run: async () => {
    const html = '<div id="review-area"></div><select id="review-request" data-request-url="/r"><option value=""></option><option value="a">a</option><option value="b">b</option></select>';
    const r = await inPage(html, ['esm/ui/Select2.js', 'esm/service/pullrequest.Timeline.js', 'esm/service/pullrequest.Reviewers.js'], async () => {
      await tick(); const $box = $('#review-request'); $box.val('a').trigger('change'); $box.val('b').trigger('change'); await requests[0].reply(500); const kept = $box.val(); await requests[1].reply(500); return [kept, $box.val() || ''];
    });
    assert.deepEqual(r, ['b', '']);
  } },
];

// 글쓰기 화면 3종(`esm/service/issue.Write.js`, `board.Write.js`, `milestone.Write.js`): 제목 Enter 이동, 제출 검증, 임시 저장 정리, 떠날 때 경고, 마일스톤 새로고침을 고정한다(시험 채우기, D-123).
import assert from 'node:assert/strict';
import { pageWith, classicFromEsm, templateSnippet } from './harness.mjs';

const ISSUE = `<form id="f"><input id="title"><textarea id="body"></textarea><input id="issueDueDate"></form><div id="upload"></div><div id="options"><a class="icon-refresh">r</a></div><div id="milestoneOption">old</div><script id="tplAttachedFile" type="text/x-tpl">TPL</script>`;
const BOARD = `<form><input id="title"><textarea id="body"></textarea></form><div id="upload"></div>`;
const MILE = `<form id="milestone-form"><input id="title"><textarea data-editor-mode="content-body"></textarea><input id="due"></form><div id="upload"></div><div id="dp"></div>`;

async function open(html, file, ctor, options, { extra = '' } = {}) {
  const page = await pageWith({ stubs: false, html, scripts: [{ content: 'window.Messages = function (k) { return k; };' }, 'common/yona.Common.js'] });
  await page.evaluate((extra) => {
    window.__alerts = []; window.__notes = []; window.__cleared = 0; window.__saved = 0; window.__dd = [];
    window.temporarySaveHandler = () => { window.__saved++; }; window.cancelAllDraftTimers = () => {}; window.removeCurrentPageTemprarySavedContent = () => { window.__cleared++; };
    yona.Files = { getUploader: () => null }; yona.Attachments = function () {};
    yona.ui = yona.ui || {}; yona.ui.Dropdown = function (o) { window.__dd.push(o.elContainer); };
    $yona.alert = (m, cb) => { window.__alerts.push(m); if (cb) cb(); }; $yona.showAlert = $yona.alert; $yona.notify = (m) => window.__notes.push(m);
    yona.http = { get: (url, cb) => { window.__got = url; setTimeout(() => cb('<!DOCTYPE html><html><body><div class="wrap"><div id="milestoneOption">new</div></div></body></html>'), 0); return {}; } };
    eval(extra);
  }, extra);
  await page.addScriptTag({ content: classicFromEsm(file) });
  await page.evaluate(([ctor, options]) => { new (ctor.split('.').reduce((o, k) => o[k], window))(options); }, [ctor, options]);
  return page;
}
const get = (page, k) => page.evaluate((k) => window[k], k);
const submit = (page, sel = 'form') => page.evaluate((sel) => { const e = $.Event('submit'); $(sel).on('submit', (ev) => ev.preventDefault()); $(sel).trigger(e); return e.isDefaultPrevented(); }, sel);
// 제출 처리기가 false를 돌려주는지 확인하려면 jQuery가 기본 동작을 막았는지 보면 된다(처리기가 false를 돌려주면 막는다).
const submitResult = (page, sel = 'form') => page.evaluate((sel) => { let native = false; $(sel).one('submit.last', (e) => { native = !e.isDefaultPrevented(); e.preventDefault(); }); $(sel).trigger('submit'); return native; }, sel);

const common = (name, file, ctor, html, opts, titleSel) => [
  { name: `${name}: 시작하면 제목에 포커스하고, 제목에서 Enter를 누르면 본문으로 포커스를 옮기며 임시 저장을 건다`, run: async () => {
    const page = await open(html, file, ctor, opts);
    assert.equal(await page.evaluate(() => document.activeElement.id), 'title'); assert.equal(await get(page, '__saved'), 1);
    const prevented = await page.evaluate(() => { const e = $.Event('keydown', { keyCode: 13, which: 13, key: 'Enter' }); $('#title').trigger(e); return [e.isDefaultPrevented(), document.activeElement.tagName]; });
    assert.deepEqual(prevented, [true, 'TEXTAREA']); assert.deepEqual(page.errors, []); await page.close();
  } },
];

/** 단추 처리기 조각을 실제 폼에 걸고, [steps]의 단추를 차례로 눌러 제출에 성공했을 때의 폼 값을 돌려준다. 제목이 비면 제출이 막힌다. */
async function draftSubmits(template, from, to, steps) {
  const page = await pageWith({ html: `<form id="issue-form"><input id="title" name="title"><input type="hidden" id="isDraft" name="isDraft" value="false"><input type="hidden" id="isPublish" name="isPublish" value="false">
    <button type="button" id="button-save">s</button><button type="submit" id="button-draft-publish">p</button><button type="button" id="draft-save-btn">d</button></form>` });
  const sent = await page.evaluate(([code, steps]) => {
    const sent = []; window.confirm = () => true; window.tippy = () => {};
    $('#issue-form').on('submit', () => $('#title').val() !== '');
    // jQuery의 제출은 처리기를 부른 뒤 폼의 submit()을 직접 부르고, 폼 값은 그 순간에 모인다
    HTMLFormElement.prototype.submit = function () { sent.push(Object.fromEntries(new FormData(this))); };
    new Function(code)();
    for (const [title, button] of steps) { $('#title').val(title); $(button).prop('disabled', false).trigger('click'); }
    return sent.map((s) => `draft=${s.isDraft} publish=${s.isPublish}`);
  }, [templateSnippet(template, from, to).replace(/\[\(\$\{.*?\}\)\]/g, 'x'), steps]);
  await page.close();
  return sent;
}

export const tests = [
  ...[['이슈 작성', 'issue.Write', ISSUE], ['게시글 작성', 'board.Write', BOARD]].map(([name, module, html]) => ({ name: `${name}: 상단의 검색 폼은 글 저장으로 다루지 않는다(제목이 비어도 막지 않고, 쓰던 글의 초안과 이탈 경고를 지우지 않는다)`, run: async () => {
    const page = await open('<form name="gnb-search-form" id="search"><input name="keyword"></form>' + html, `esm/service/${module}.js`, `yona.${module}`, {});
    assert.equal(await submitResult(page, '#search'), true, '제목이 비어도 검색은 된다'); assert.deepEqual(await get(page, '__alerts'), []);
    await page.evaluate(() => { $('#title').val('제목'); $('#body').trigger('focus').val('쓰던 글'); });
    assert.equal(await submitResult(page, '#search'), true); assert.equal(await get(page, '__cleared'), 0, '초안을 지우면 안 된다');
    assert.match(await page.evaluate(() => { const e = $.Event('beforeunload'); $(window).trigger(e); return String(e.result); }), /beforeunload/); await page.close();
  } })),
  { name: '이슈 작성: 막힌 초안 저장 뒤에 저장을 누르면 초안이 아니라 이슈로 보낸다', run: async () => {
    assert.deepEqual(await draftSubmits('issue/create.html', 'function submitWith(', '    });\n</script>', [['', '#draft-save-btn'], ['제목', '#button-save'], ['제목', '#draft-save-btn']]), ['draft=false publish=false', 'draft=true publish=false']);
  } },
  { name: '이슈 수정: 막힌 게시와 초안 저장은 다음 단추에 영향을 주지 않는다', run: async () => {
    const run = (steps) => draftSubmits('issue/edit.html', 'function submitWith(', '    });\n</script>', steps);
    assert.deepEqual(await run([['', '#button-draft-publish'], ['제목', '#draft-save-btn']]), ['draft=true publish=false']);
    assert.deepEqual(await run([['', '#draft-save-btn'], ['제목', '#button-draft-publish']]), ['draft=false publish=true']);
  } },
  ...common('이슈 작성', 'esm/service/issue.Write.js', 'yona.issue.Write', ISSUE, {}),
  ...common('게시글 작성', 'esm/service/board.Write.js', 'yona.board.Write', BOARD, {}),
  ...common('마일스톤 작성', 'esm/service/milestone.Write.js', 'yona.milestone.Write', MILE, { elDatePicker: '#dp', elDueDate: '#due' }),

  { name: '이슈 작성: 제목이 비면 알림창을 띄우고 제목에 포커스한 채 제출을 막는다. 임시 저장은 지우지 않는다', run: async () => {
    const page = await open(ISSUE, 'esm/service/issue.Write.js', 'yona.issue.Write', {});
    await page.evaluate(() => { $('#body').trigger('focus'); document.getElementById('body').blur(); });
    assert.equal(await submitResult(page), false); assert.deepEqual(await get(page, '__alerts'), ['issue.error.emptyTitle']); assert.equal(await get(page, '__cleared'), 0); assert.equal(await page.evaluate(() => document.activeElement.id), 'title'); await page.close();
  } },
  { name: '이슈 작성: 마감일 형식이 틀리면 알림만 띄우고 막으며, 제목이 있고 마감일이 올바르면 임시 저장을 지우고 통과시킨다', run: async () => {
    const page = await open(ISSUE, 'esm/service/issue.Write.js', 'yona.issue.Write', {});
    await page.evaluate(() => { $('#title').val('제목'); $('#issueDueDate').val('zzz'); });
    assert.equal(await submitResult(page), false); assert.deepEqual(await get(page, '__notes'), ['issue.error.invalid.duedate']);
    await page.evaluate(() => { $('#issueDueDate').val('2030-01-01'); });
    assert.equal(await submitResult(page), true); assert.equal(await get(page, '__cleared'), 1); await page.close();
  } },
  { name: '이슈 작성: 본문에 포커스한 뒤 내용이 있으면 떠날 때 경고 문구를 돌려주고, 제출하면 그 경고를 뗀다', run: async () => {
    const page = await open(ISSUE, 'esm/service/issue.Write.js', 'yona.issue.Write', {});
    const r = await page.evaluate(() => { $('#body').trigger('focus'); $('#body').val('내용'); const e = $.Event('beforeunload'); $(window).trigger(e); const warned = e.result; $('#title').val('t'); $('form').on('submit', (ev) => ev.preventDefault()).trigger('submit'); const e2 = $.Event('beforeunload'); $(window).trigger(e2); return [warned, e2.result]; });
    assert.deepEqual(r, ['issue.error.beforeunload', undefined]); await page.close();
  } },
  { name: '게시글 작성: 제목이 비면 알림창을 띄우고 제출을 막으며, 있으면 임시 저장을 지우고 통과시킨다', run: async () => {
    const page = await open(BOARD, 'esm/service/board.Write.js', 'yona.board.Write', {});
    assert.equal(await submitResult(page), false); assert.deepEqual(await get(page, '__alerts'), ['post.error.emptyTitle']); assert.equal(await get(page, '__cleared'), 0);
    await page.evaluate(() => { $('#title').val('제목'); }); assert.equal(await submitResult(page), true); assert.equal(await get(page, '__cleared'), 1); await page.close();
  } },
  { name: '게시글 작성: 본문에 포커스한 뒤 내용이 있으면 떠날 때 경고 문구를 돌려준다', run: async () => {
    const page = await open(BOARD, 'esm/service/board.Write.js', 'yona.board.Write', {});
    const r = await page.evaluate(() => { $('#body').trigger('focus'); $('#body').val('내용'); const e = $.Event('beforeunload'); $(window).trigger(e); return e.result; });
    assert.equal(r, 'post.error.beforeunload'); await page.close();
  } },

  { name: '마일스톤 작성: 제목, 내용이 비면 각각 알림을 띄우고 막는다. 마감일은 YYYY-MM-DD 모양이 아니면 막는다', run: async () => {
    const page = await open(MILE, 'esm/service/milestone.Write.js', 'yona.milestone.Write', { elDatePicker: '#dp', elDueDate: '#due' });
    assert.equal(await submitResult(page, '#milestone-form'), false);
    await page.evaluate(() => { $('#title').val('제목'); }); assert.equal(await submitResult(page, '#milestone-form'), false);
    await page.evaluate(() => { $('textarea').val('내용'); $('#due').val('2030/01/01'); }); assert.equal(await submitResult(page, '#milestone-form'), false);
    assert.deepEqual(await get(page, '__alerts'), ['milestone.error.title', 'milestone.error.content', 'milestone.error.duedateFormat']); await page.close();
  } },
  { name: '마일스톤 작성: 모두 올바르면 임시 저장을 지우고 통과시킨다', run: async () => {
    const page = await open(MILE, 'esm/service/milestone.Write.js', 'yona.milestone.Write', { elDatePicker: '#dp', elDueDate: '#due' });
    await page.evaluate(() => { $('#title').val('제목'); $('textarea').val('내용'); $('#due').val('2030-01-01'); });
    assert.equal(await submitResult(page, '#milestone-form'), true); assert.equal(await get(page, '__cleared'), 1); await page.close();
  } },
];

import assert from 'node:assert/strict';
import { pageWith, classicFromEsm } from './harness.mjs';

const HTML = `<form><div class="textarea-box"><textarea></textarea></div><div class="attachment-files"></div><input type="hidden" class="temporaryUploadFiles" value=""><input type="file" class="file-upload__input" multiple></form>`;
const STUBS = { content: `
  window.NProgress = { start: function () {}, done: function () {} };
  window.$yona = window.$yona || {}; $yona.formatFileSize = function (n) { return n + 'B'; };
  window.__posts = [];
  ((window.yona = window.yona || {}).http = (window.yona.http || {})).post = function (u) { window.__posts.push(u); var d = $.Deferred(); return d.promise(); };` };

/** 파일 입력에 [count]개를 올리면 서버가 [ids]를 차례로 돌려주는 상황을 만든다. */
async function upload(ids, doDelete) {
  const page = await pageWith({ html: HTML, scripts: [STUBS] });
  await page.evaluate(() => { window.__src = null; });
  await page.addScriptTag({ content: classicFromEsm('esm/CommentAttachmentsUpdate.js') });
  const state = await page.evaluate(async ([list, doDelete]) => {
    var n = 0;
    ((window.yona = window.yona || {}).http = (window.yona.http || {})).ajax = function () {
      var d = $.Deferred(); var id = list[n++];
      setTimeout(function () { d.resolve({ id: id, name: 'f' + id + '.txt', url: '/f/' + id, mimeType: 'text/plain', size: 1 }); }, 0);
      return d.promise();
    };
    var input = $('.file-upload__input')[0];
    // 같은 입력에서 올리는 일을 두 번 되풀이한다: 첫 번째에는 파일 하나, 두 번째에도 하나
    for (var round = 0; round < list.length; round++) {
      var dt = new DataTransfer(); dt.items.add(new File(['x'], 'a.txt')); input.files = dt.files;
      $(input).trigger('change');
      await new Promise((r) => setTimeout(r, 30));
    }
    if (doDelete) $('.attachment-files .btn-delete').first().trigger('click');
    return { ids: $('.temporaryUploadFiles').val(), posts: window.__posts.slice() };
  }, [ids, doDelete]);
  const errors = page.errors; await page.close();
  return { ...state, errors };
}


/** 파일을 [responses]의 수만큼 한 번에 올린다(`status`가 있으면 실패 응답이다). [paste]이면 이미지를 붙여넣는다. */
async function uploadAll(responses, paste = false) {
  const page = await pageWith({ html: HTML, scripts: [STUBS] });
  await page.evaluate(() => { window.__notes = []; window.__np = []; window.NProgress = { start: () => window.__np.push('start'), done: () => window.__np.push('done') }; $yona.notify = (m) => window.__notes.push(m); window.Messages = (...a) => a.join('|'); });
  await page.addScriptTag({ content: classicFromEsm('esm/CommentAttachmentsUpdate.js') });
  const r = await page.evaluate(async ([responses, paste]) => {
    let n = 0; yona.http.ajax = () => { const x = responses[n++]; return new Promise((ok, bad) => setTimeout(() => (x.status ? bad(x) : ok(x)), 0)); };
    if (paste) {
      const items = responses.map(() => ({ kind: 'file', type: 'image/png', getAsFile: () => new File(['x'], 'image.png', { type: 'image/png' }) }));
      $('textarea').trigger($.Event('paste', { originalEvent: { preventDefault() {}, clipboardData: { items } } }));
    } else {
      const dt = new DataTransfer(); responses.forEach((_, i) => dt.items.add(new File(['x'], i + '.txt'))); $('.file-upload__input')[0].files = dt.files; $('.file-upload__input').trigger('change');
    }
    await new Promise((x) => setTimeout(x, 150));
    return { xss: window.__xss === 1, notes: window.__notes, progress: window.__np, cards: $('.attached-file').map((i, e) => ({ text: $(e).find('.name').text(), name: e.getAttribute('data-name'), mime: e.getAttribute('data-mime'), href: e.getAttribute('data-href'), id: $(e).find('.btn-delete').attr('data-id'), extra: $(e).find('img, b').length })).get() };
  }, [responses, paste]);
  r.errors = page.errors; await page.close(); return r;
}

export const tests = [
  { name: '올린 파일의 이름과 종류에 든 HTML은 실행되지 않고 글자로 남는다', async run() {
    const name = '<img src=x onerror=window.__xss=1>".png';
    const r = await uploadAll([{ id: 3, name, url: '/f/3', mimeType: 'image/png"><b>', size: 1 }]);
    assert.deepEqual(r.errors, []); assert.equal(r.xss, false, '파일 이름의 스크립트가 실행되었다');
    assert.deepEqual(r.cards, [{ text: name, name, mime: 'image/png"><b>', href: '/f/3', id: '3', extra: 0 }]);
  } },
  { name: '일부 파일이 실패하면 상태에 맞는 문구로 알리고 진행 막대를 끝낸다', async run() {
    const r = await uploadAll([{ id: 3, name: 'a.txt', url: '/f/3', mimeType: 'text/plain', size: 1 }, { status: 413, statusText: 'Payload Too Large' }]);
    assert.deepEqual(r.errors, []); assert.deepEqual(r.notes, ['common.attach.error.upload|413|Payload Too Large']); assert.deepEqual(r.progress, ['start', 'done']); assert.equal(r.cards.length, 1);
  } },
  { name: '붙여넣은 이미지의 업로드가 실패해도 문구로 알리고 진행 막대를 끝낸다', async run() {
    const r = await uploadAll([{ status: 500, statusText: 'Server Error' }], true);
    assert.deepEqual(r.errors, []); assert.deepEqual(r.notes, ['common.attach.error.upload|500|Server Error']); assert.deepEqual(r.progress, ['start', 'done']);
  } },
  { name: '같은 파일 아이디가 숫자로 다시 와도 목록에 한 번만 들어간다 (C008)', async run() {
    const r = await upload([5, 5], false);
    assert.deepEqual(r.errors, [], r.errors.join(' / '));
    assert.equal(r.ids, '5', '아이디가 중복되었다: ' + r.ids);
  } },
  { name: '업로드를 거듭해도 삭제 단추는 한 번만 요청을 보낸다 (C007)', async run() {
    const r = await upload([5, 6, 7], true);
    assert.deepEqual(r.errors, [], r.errors.join(' / '));
    assert.equal(r.posts.length, 1, '삭제 요청이 ' + r.posts.length + '번 나갔다');
  } },
  { name: '댓글 첨부: 하위 경로에 올린 서버에서 본문 링크와 지우기 주소에 접두어를 붙인다', async run() {
    const page = await pageWith({ html: HTML, scripts: [STUBS, { content: 'window.yonaContextPath = "/yona";' }, 'esm/CommentAttachmentsUpdate.js'] });
    const r = await page.evaluate(async () => { yona.http.ajax = () => Promise.resolve({ id: 5, name: 'a.txt', url: '/files/5', mimeType: 'text/plain', size: 1 }); const input = $('.file-upload__input')[0]; const dt = new DataTransfer(); dt.items.add(new File(['x'], 'a.txt')); input.files = dt.files; $(input).trigger('change'); await new Promise((x) => setTimeout(x, 30)); return [$('textarea').val().trim(), $('.attached-file').attr('data-href')]; });
    await page.close(); assert.deepEqual(r, ['[a.txt](/yona/files/5)', '/yona/files/5']);
  } },
  { name: '방금 올린 첨부의 지우기 단추에는 화면 읽기 도구가 읽을 이름이 있다', async run() {
    const page = await pageWith({ html: HTML, scripts: [STUBS] }); await page.addScriptTag({ content: classicFromEsm('esm/CommentAttachmentsUpdate.js') });
    const r = await page.evaluate(async () => { yona.http.ajax = () => Promise.resolve({ id: 1, name: 'a.txt', url: '/f/1', mimeType: 'text/plain', size: 1 }); const input = $('.file-upload__input')[0]; const dt = new DataTransfer(); dt.items.add(new File(['x'], 'a.txt')); input.files = dt.files; $(input).trigger('change'); await new Promise((x) => setTimeout(x, 30)); return $('.attachment-files .btn-delete').attr('aria-label'); });
    assert.deepEqual(page.errors, []); await page.close(); assert.equal(r, 'button.delete');
  } },
];

import assert from 'node:assert/strict';
import { pageWith, FAKE_XHR } from './harness.mjs';

const HTML = `<form id="f"><div id="c"><ul class="attached-files"></ul><p class="help"></p><input type="file"><textarea id="t"></textarea></div></form>`;
const STUBS = { content: `
  window.$yona = window.$yona || {}; $yona.formatFileSize = function (n) { return n + 'B'; };
  window.NProgress = { done: function () {} };
  $.tmpl = function () { return $('<li class="attach"><div class="progress"><div class="bar"></div></div></li>'); };
  $yona.notify = function (m) { (window.__notified = window.__notified || []).push(m); };` };

/** 임시 링크가 들어간 업로드를 시작하고 서버 응답으로 [response]를 돌려준 뒤 상태를 읽는다. */
async function uploadWith(response) {
  const page = await pageWith({ html: HTML, scripts: [STUBS, { content: FAKE_XHR }, 'esm/Files.js', 'esm/Attachments.js'] });
  const state = await page.evaluate(async (resp) => {
    yona.Files.init({ sUploadURL: '/up' });
    new yona.Attachments({ elContainer: $('#c')[0], elTextarea: $('#t')[0], sUploaderId: 'ns', targetFormId: $('#f') });
    var id = null;
    yona.Files.attach('beforeUpload', function (d) { id = d.oFile.nSubmitId; $('#t').val('앞 <!--_' + id + '_--> 뒤'); }, 'ns');
    var file = new File(['x'], 'a.txt');
    yona.Files.uploadFile(file, 'ns');
    window.__xhrs[0].finish(200, 'OK', 'application/json', JSON.stringify(resp));
    await new Promise((r) => setTimeout(r, 30));
    return { text: $('#t').val(), ids: $('input[name=temporaryUploadFiles]').val(), notified: window.__notified || [] };
  }, response);
  const errors = page.errors; await page.close();
  return { ...state, errors };
}

export const tests = [
  { name: '올린 파일의 이름에 든 HTML은 목록과 동영상 링크 어디에서도 실행되지 않고 글자로 남는다', async run() {
    const name = 'a<img src=x onerror=window.__xss=1>.mp4';
    const page = await pageWith({ html: HTML, scripts: [STUBS, { content: FAKE_XHR }, 'esm/Files.js', 'esm/Attachments.js'] });
    const r = await page.evaluate(async (name) => {
      yona.Files.init({ sUploadURL: '/up' });
      new yona.Attachments({ elContainer: $('#c')[0], elTextarea: $('#t')[0], sUploaderId: 'ns', targetFormId: $('#f'), sTplFileItem: '<li class="attached-file"><i class="mimetype"></i><strong class="name">{{fileName}}</strong><span class="size"></span><div class="progress"><div class="bar"></div></div></li>' });
      yona.Files.attach('beforeUpload', function (d) { $('#t').val('<!--_' + d.oFile.nSubmitId + '_-->'); }, 'ns');
      yona.Files.uploadFile(new File(['x'], 'a.mp4'), 'ns');
      window.__xhrs[0].finish(200, 'OK', 'application/json', JSON.stringify({ id: 7, name: name, url: '/f/7', mimeType: 'video/mp4', size: 1 }));
      await new Promise((r) => setTimeout(r, 200));
      return { xss: window.__xss === 1, name: $('.attached-file .name').text(), imgs: $('.attached-file img').length, text: $('#t').val() };
    }, name);
    assert.deepEqual(page.errors, []); await page.close();
    assert.equal(r.xss, false, '파일 이름의 스크립트가 실행되었다'); assert.deepEqual([r.name, r.imgs], [name, 0]);
    assert.ok(r.text.startsWith('<video') && r.text.endsWith(`</video>[${name}](/f/7) `), r.text);
  } },
  { name: '응답 검증에 실패하면 오류 없이 임시 링크를 지우고 아이디를 등록하지 않는다 (C005, C006)', async run() {
    const r = await uploadWith({ id: 7 });
    assert.deepEqual(r.errors, [], r.errors.join(' / '));
    assert.equal(r.ids, '', '검증에 실패한 파일 아이디가 등록되었다: ' + r.ids);
    assert.ok(!r.text.includes('<!--_'), '임시 링크가 남았다: ' + r.text);
    assert.equal(r.notified.length, 1);
  } },
  { name: '올바른 응답이면 아이디를 등록한다', async run() {
    const r = await uploadWith({ id: 7, name: 'a.txt', url: '/f/7', mimeType: 'text/plain', size: 1 });
    assert.deepEqual(r.errors, [], r.errors.join(' / '));
    assert.equal(r.ids, '7');
  } },
];

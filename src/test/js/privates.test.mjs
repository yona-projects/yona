import assert from 'node:assert/strict';
import { pageWith, sourceSnippet } from './harness.mjs';

export const tests = [
  { name: '이슈 목록을 읽은 뒤 하위 이슈 스크립트가 없는 화면에서도 오류가 나지 않는다 (R-69)', async run() {
    const code = sourceSnippet('esm/service/issue.List.js', 'function _onLoadIssueList(){', 'function _listHoverEffect');
    const page = await pageWith({ html: '' });
    const out = await page.evaluate((src) => {
      var noop = 'var NProgress={done:function(){}},htInitialOptions={};' +
        ['_initElement', '_initPagination', '_initSelect2', '_initCalendar', '_initImplicitTitlePrefix', '_addEventAtOrganizationIssueSearchPage', '_listHoverEffect', '_initTwoColumnMode', '_initShowChildList'].map(function (n) { return 'function ' + n + '(){}'; }).join(';') + ';';
      try { new Function(noop + src + '; _onLoadIssueList();')(); } catch (e) { return e.message; }
      return 'ok';
    }, code);
    await page.close();
    assert.equal(out, 'ok', out);
  } },
  { name: '붙일 라벨이 목록 전체에서 하나도 남지 않으면 라벨 붙이기 단추를 끄고, 하나라도 남으면 켠다 (C011, A-522)', async run() {
    const code = sourceSnippet('esm/service/issue.MassUpdate.js', 'function _setAttachLabelList(labelsByCategory, nLength){', '분류의 라벨이 모두 숨었으면');
    const page = await pageWith({ html: '<ul id="attach"><li data-value="7"></li></ul><button id="btn"></button>' });
    // 고른 이슈 [nLength]개가 모두 가진 라벨은 목록에서 숨겨진다. 숨겨지지 않은 라벨이 남았는지로 단추를 정한다
    const run = (labels, nLength) => page.evaluate(([src, labels, nLength]) => {
      $('#attach li').show();
      var htVar = {}, htElement = { welAttachLabels: $('#attach'), welBtnAttachingLabel: $('#btn') };
      function _hideCategoryWithoutVisibleLabels() {}
      new Function('htVar', 'htElement', '_hideCategoryWithoutVisibleLabels', src.replace(/\/\*\*[^]*$/, '') + '; _setAttachLabelList(new Map(' + JSON.stringify(labels) + '), ' + nLength + ');')(htVar, htElement, _hideCategoryWithoutVisibleLabels);
      return $('#btn').prop('disabled');
    }, [code, labels, nLength]);
    const allAttached = [[1, { name: 'bug', labels: { 7: { issues: [1, 2], exclusive: false } } }]];
    const disabledWhenAllAttached = await run(allAttached, 2);
    const disabledWhenSomeLeft = await run(allAttached, 3);
    await page.close();
    assert.equal(disabledWhenAllAttached, true, '붙일 라벨이 없는데 단추가 켜져 있다');
    assert.equal(disabledWhenSomeLeft, false, '붙일 라벨이 남았는데 단추가 꺼져 있다');
  } },
  { name: '라벨 목록을 만들 때 htLabel이 전역 변수로 새지 않는다 (C113-2)', async run() {
    const code = sourceSnippet('esm/service/issue.MassUpdate.js', 'function _setAttachLabelList(labelsByCategory, nLength){', '분류의 라벨이 모두 숨었으면');
    const page = await pageWith({ html: '<ul id="attach"><li data-value="7"></li></ul><button id="btn"></button>' });
    const leaked = await page.evaluate((src) => {
      var htVar = {}, htElement = { welAttachLabels: $('#attach'), welBtnAttachingLabel: $('#btn') };
      function _hideCategoryWithoutVisibleLabels() {}
      new Function('htVar', 'htElement', '_hideCategoryWithoutVisibleLabels', src.replace(/\/\*\*[^]*$/, '') + '; _setAttachLabelList(new Map([[1, { name: "bug", labels: { 7: { issues: [1], exclusive: false } } }]]), 2);')(htVar, htElement, _hideCategoryWithoutVisibleLabels);
      return typeof window.htLabel;
    }, code);
    await page.close();
    assert.equal(leaked, 'undefined');
  } },
];

export const labelTests = [
  { name: '프로젝트 라벨은 입력값을 글자로 넣고 HTML로 해석하지 않는다 (C027)', async run() {
    const code = sourceSnippet('esm/service/site.MassMail.js', 'function _createProjectLabel(sName) {', '/**\n     * Append the given projects');
    const page = await pageWith({ html: '<div id="out"></div>' });
    const out = await page.evaluate((src) => {
      var make = new Function('$', src + '; return _createProjectLabel;')(window.$);
      var el = make('<img src=x onerror="window.__xss=1">');
      $('#out').append(el);
      return { xss: window.__xss === 1, imgs: $('#out img').length, firstText: el[0].childNodes[0].nodeValue.trim() };
    }, code);
    await page.close();
    assert.equal(out.xss, false); assert.equal(out.imgs, 0);
    assert.equal(out.firstText, '<img src=x onerror="window.__xss=1">');
  } },
];
tests.push(...labelTests);

// 화면 스크립트(JS) 결함 수정을 검증하는 시험 도구이다. 실제 JS 파일을 Playwright(Chromium)에 불러 DOM을 만들고 함수를 실행한다.
// 실행: `npm ci --prefix src/test/js`로 Playwright를, `./gradlew installTs compileSass`로 tsc와 화면 CSS를 준비한 뒤 저장소 루트에서 `node src/test/js/run.mjs`.
// CI의 `JavaScript / Chromium` 작업이 같은 순서로 실행한다.
import { chromium } from 'playwright';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

export const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../../..');
export const JS = path.join(ROOT, 'src/main/resources/static/assets/javascripts');

let browser;
export async function launch() { browser ||= await chromium.launch(); return browser; }
export async function close() { await browser?.close(); browser = null; }
/** 열려 있는 페이지와 문맥을 모두 닫는다. `run.mjs`가 시험마다 불러, 단언이 실패해 스스로 닫지 못한 페이지도 남지 않는다. */
export async function closePages() { await Promise.all((browser?.contexts() ?? []).map((ctx) => ctx.close())); }

/** 모든 모듈이 쓰는 최소한의 공통 도우미이다(`$yona.createNamespace` 등). 실제 yona.Common.js는 쓰지 않는다. */
export const COMMON_STUBS = `
  window.$yona = {
    createNamespace: function (ns) {
      var parts = ns.split('.'), parent = window, name = null;
      for (var i = 0; i < parts.length; i++) {
        name = parts[i];
        if (i === parts.length - 1) break;
        if (typeof parent[name] !== 'object') parent[name] = {};
        parent = parent[name];
      }
      return { container: parent, name: name };
    },
    escapeHtml: function (v) { return ('' + v).split('<').join('&lt;').split('>').join('&gt;').split('"').join('&#34;').split("'").join('&#39;'); },
    alert: function (m) { (window.__alerts = window.__alerts || []).push(m); },
    showAlert: function (m) { (window.__alerts = window.__alerts || []).push(m); },
    notify: function (m) { (window.__notified = window.__notified || []).push(m); }
  };
  // 실제 yona.Common.js의 render, renderElement와 같은 동작의 대역이다(실제 구현은 template.test.mjs가 검증한다)
  Mustache.escape = function (v) { return ('' + v).split('<').join('&lt;').split('>').join('&gt;').split('"').join('&#34;').split("'").join('&#39;'); };
  window.$yona.render = function (t, d) { if (typeof t !== 'string') return $(); return $($.parseHTML(Mustache.render(t, d == null ? {} : d).trim())); };
  window.$yona.renderElement = function (el, d) { return window.$yona.render($(el).html(), d); };
  window.Messages = function (key) { return key; };
  window.bootstrap = { Modal: { getOrCreateInstance: function () { return { show: function () { (window.__modal = window.__modal || []).push('show'); }, hide: function () {} }; } } };
  window.yona = window.yona || {}; yona.ui = yona.ui || {}; yona.ui.Typeahead = function () {};
`;

/** jQuery 4가 지우는 API와 `$.expr.filters`를 jQuery 3.7.1에서 없앤다. */
export const JQUERY4_REMOVALS = `
  ['trim', 'parseJSON', 'isNumeric', 'isFunction', 'isArray', 'isWindow', 'camelCase', 'nodeName', 'type', 'now', 'unique'].forEach(function (k) { delete jQuery[k]; });
  delete jQuery.expr.filters;
`;

/** 공통 도우미 모듈의 `import`이다. 시험에서는 이 모듈들이 등록한 전역에서 읽는다. */
const UTIL_IMPORT = /^import \{ ([^}]*) \} from "\.{1,2}\/(util|dates|content)\.js";$/gm;

/**
 * ES 모듈 `esm/http.js`를 클래식 스크립트로 바꿔 돌려준다. 클래식 스크립트 시험이 모듈 로더 없이도 실제 `yona.http`(fetch 구현)를 쓰게 하려는 것이다.
 * `import`와 `export`를 걷어내고 `register("yona.http", http)`를 전역 대입으로 바꾼다.
 */
export function classicHttpSource() {
  const src = fs.readFileSync(path.join(JS, 'esm/http.js'), 'utf8')
    .replace(UTIL_IMPORT, 'const { $1 } = window.yona.$2;')
    .replace(/^import .*$/gm, '')
    .replace(/^export (function|const) /gm, '$1 ')
    .replace('register("yona.http", http);', 'window.yona = window.yona || {}; window.yona.http = http;');
  return `(function () {\n${src}\n})();`;
}

/**
 * `esm/` 아래 ES 모듈을 클래식 스크립트로 바꿔 돌려준다(모듈 로더 없이 시험하려는 것이다). `import`를 걷어내고 `export`를 지우며, `register`는 같은 일을 하는 지역 함수로 바꾼다.
 * 모듈과 같은 엄격 모드(`"use strict"`)로 돌려 선언 없는 대입 같은 오류가 시험에서 드러나게 한다.
 */
export function classicFromEsm(relativePath) {
  const src = fs.readFileSync(path.join(JS, relativePath), 'utf8')
    .replace(UTIL_IMPORT, 'const { $1 } = window.yona.$2;')
    // 화면 수명주기(`core/page.js`)는 TypeScript 산출물이라 여기서는 같은 모양의 대역(`PAGE_LIFECYCLE`)을 쓴다
    .replace(/^import \{ ([^}]*) \} from "\.{1,2}\/core\/page\.js";$/gm, 'const { $1 } = window.__pageLifecycle;')
    // 풀 리퀘스트 화면 모듈끼리 함께 쓰는 함수이다. 시험은 `pullrequest.Timeline.js`를 먼저 불러온다
    .replace(/^import \{ ([^}]*) \} from "\.\/pullrequest\.Timeline\.js";$/gm, 'const { $1 } = window.yona.pullrequest.Timeline;')
    // 프로젝트와 조직의 구성원 화면이 함께 쓰는 함수이다. 화면 모듈의 시험이 따로 불러오지 않아도 되게 본문을 그대로 넣는다
    .replace(/^import \{ [^}]* \} from "\.\/member\.Role\.js";$/gm, () => fs.readFileSync(path.join(JS, 'esm/service/member.Role.js'), 'utf8').replace(UTIL_IMPORT, 'const { $1 } = window.yona.$2;'))
    .replace(/^import .*$/gm, '')
    .replace(/^export default (\w+);\s*$/gm, '')
    .replace(/^export \{[^}]*\};?\s*$/gm, '')
    .replace(/^export (function|const|class) /gm, '$1 ');
  const register = 'const register = (p, v) => { const parts = p.split("."); let n = window; parts.slice(0, -1).forEach((k) => { if (n[k] == null) n[k] = {}; n = n[k]; }); n[parts[parts.length - 1]] = v; return v; };';
  return `(function () { "use strict"; ${register}\n${src}\n})();`;
}

/** `core/page.js`(화면을 떠날 때의 정리)의 대역이다. 시험이 `__pageLifecycle.runPageLeave()`로 본문 교체를 흉내 낸다. */
const PAGE_LIFECYCLE = `
  window.__pageLifecycle = { handlers: [], onPageLeave: function (f) { window.__pageLifecycle.handlers.push(f); },
    runPageLeave: function () { window.__pageLifecycle.handlers.splice(0).forEach(function (f) { f(); }); } };
`;

/**
 * 새 페이지를 만든다. [html]을 본문으로 하고 [scripts](JS 디렉터리 기준 경로 또는 `{content}`)를 차례로 불러온다.
 * 페이지에서 난 스크립트 오류는 `page.errors`에 모인다.
 * [url](`http://t.test/...`)을 주면 그 주소의 문서로 연다. 같은 출처의 어느 주소로 가도 같은 본문을 돌려주므로 화면 이동의 주소를 확인할 수 있고, 문서를 요청한 주소는 `page.documents`에 모인다.
 */
export async function pageWith({ html = '', scripts = [], stubs = true, jq4 = true, url = null } = {}) {
  const b = await launch();
  const page = await b.newPage();
  page.errors = [];
  page.on('pageerror', (e) => page.errors.push(String(e.message || e)));
  const body = `<!doctype html><html><head><meta charset="utf-8"></head><body>${html}</body></html>`;
  if (url) {
    page.documents = [];
    await page.route(new URL(url).origin + '/**', (route) => {
      const request = route.request();
      if (!request.isNavigationRequest()) return route.fulfill({ status: 404, body: '' });
      page.documents.push(request.url());
      return route.fulfill({ contentType: 'text/html; charset=utf-8', body });
    });
    await page.goto(url);
  } else await page.setContent(body);
  await page.addScriptTag({ path: path.join(JS, 'lib/jquery/jquery-3.7.1.js') });
  // jQuery 4처럼 지워지는 API를 없앤 환경에서 시험한다(`Jquery4ReadinessTest`, D-103). 앱 코드와 플러그인이 표준 JS만 쓰는지 실제로 실행해 확인한다.
  if (jq4) await page.evaluate(JQUERY4_REMOVALS);
  if (stubs) {
    await page.addScriptTag({ path: path.join(JS, 'lib/mustache.js') });
    await page.addScriptTag({ content: COMMON_STUBS });
  }
  await page.addScriptTag({ content: classicFromEsm('esm/util.js') });
  await page.addScriptTag({ content: classicHttpSource() });
  await page.addScriptTag({ content: classicFromEsm('esm/dates.js') });
  await page.addScriptTag({ content: PAGE_LIFECYCLE });
  await page.addScriptTag({ content: classicFromEsm('esm/content.js') });
  for (const s of scripts) await page.addScriptTag(typeof s === 'string' ? (s.startsWith('esm/') ? { content: classicFromEsm(s) } : { path: path.join(JS, s) }) : s);
  return page;
}

/**
 * Thymeleaf 템플릿의 인라인 스크립트 조각을 [from]부터 [to] 직전까지 잘라 돌려준다.
 * `/*[[...]]*\/ ""` 꼴의 인라인 표현은 주석과 빈 문자열이라 그대로 실행해도 문법이 맞는다.
 */
import fs from 'node:fs';
export function templateSnippet(relativePath, from, to) {
  const text = fs.readFileSync(path.join(ROOT, 'src/main/resources/templates', relativePath), 'utf8');
  const start = text.indexOf(from);
  if (start < 0) throw new Error(`시작 표지를 찾지 못했다: ${from}`);
  const end = to ? text.indexOf(to, start) : text.length;
  if (end < 0) throw new Error(`끝 표지를 찾지 못했다: ${to}`);
  return text.slice(start, end);
}

/** JS 소스 파일에서 [from]부터 [to] 직전까지 잘라 돌려준다. 모듈 안쪽 비공개 함수를 따로 시험할 때 쓴다. */
export function sourceSnippet(relativePath, from, to) {
  const text = fs.readFileSync(path.join(JS, relativePath), 'utf8');
  const start = text.indexOf(from);
  if (start < 0) throw new Error(`시작 표지를 찾지 못했다: ${from}`);
  const end = to ? text.indexOf(to, start) : text.length;
  if (end < 0) throw new Error(`끝 표지를 찾지 못했다: ${to}`);
  return text.slice(start, end);
}

/**
 * 가짜 `XMLHttpRequest`. 요청마다 `window.__xhrs`에 쌓이고, 시험이 `finish`, `fail`, `progress`로 서버 응답을 흉내 낸다.
 * `open`, `setRequestHeader`, `send`로 받은 값은 `method`, `url`, `headers`, `body`에 남는다.
 */
export const FAKE_XHR = `
  window.__xhrs = [];
  window.XMLHttpRequest = function () {
    var x = this; window.__xhrs.push(x);
    x.headers = {}; x.listeners = {}; x.upload = { listeners: {}, addEventListener: function (t, f) { this.listeners[t] = f; } };
    x.open = function (m, u) { x.method = m; x.url = u; };
    x.setRequestHeader = function (k, v) { x.headers[k] = v; };
    x.send = function (d) { x.body = d; };
    x.addEventListener = function (t, f) { x.listeners[t] = f; };
    x.getResponseHeader = function (n) { return String(n).toLowerCase() === 'content-type' ? (x.contentType || null) : null; };
    x.finish = function (status, statusText, contentType, text) { x.status = status; x.statusText = statusText; x.contentType = contentType; x.responseText = text; x.readyState = 4; x.listeners.load && x.listeners.load({ type: 'load' }); };
    x.fail = function () { x.status = 0; x.statusText = ''; x.responseText = ''; x.readyState = 4; x.listeners.error && x.listeners.error({ type: 'error' }); };
    x.progress = function (loaded, total, computable) { x.upload.listeners.progress && x.upload.listeners.progress({ type: 'progress', loaded: loaded, total: total, lengthComputable: computable !== false }); };
  };
`;

/**
 * ES 모듈을 시험하는 페이지를 연다. 모듈은 http 출처가 있어야 하므로 `http://esm.test/assets/javascripts/**`를 저장소의 파일로 내려 주고,
 * 레이아웃과 같은 import map(`yona/` 접두어)과 진입점 `esm/index.js`(`<script type="module">`)를 넣는다. 진입점이 `yona.esm.ready`가 될 때까지 기다린다.
 * [bodyHtml]은 본문, [head]는 import map 뒤에 넣을 글이다.
 */
/** 레이아웃의 클래식 스크립트(번들 yona-layout.js의 jQuery와 yona.Common.js, yona-common.js의 Mustache와 xss)와 같은 것을 head에 둔다. 진입점 모듈이 이것들을 전제로 한다. */
export const PRELUDE = ['lib/jquery/jquery-3.7.1.js', 'lib/mustache.js', 'common/yona.Common.js', 'lib/xss.js'].map((f) => `<script src="/assets/javascripts/${f}"></script>`).join('')
  + '<script>window.Messages = window.Messages || function (k) { return k; };</script>';

export async function esmPage({ bodyHtml = '', head = '', entry = true, prelude = true } = {}) {
  const b = await launch();
  const ctx = await b.newContext();
  const page = await ctx.newPage();
  page.errors = [];
  page.on('pageerror', (e) => page.errors.push(String(e.message || e)));
  await page.route('http://esm.test/**', (route) => {
    const url = new URL(route.request().url());
    if (url.pathname === '/page') {
      return route.fulfill({ contentType: 'text/html', body: `<!doctype html><html><head><meta charset="utf-8"><script type="importmap">{"imports": {"yona/": "/assets/javascripts/esm/"}}</script>${prelude ? PRELUDE : ''}${head}</head><body>${bodyHtml}${entry ? '<script type="module" src="/assets/javascripts/esm/index.js"></script>' : ''}</body></html>` });
    }
    const file = path.join(JS, url.pathname.replace('/assets/javascripts/', ''));
    if (url.pathname.startsWith('/assets/javascripts/') && fs.existsSync(file) && fs.statSync(file).isFile()) {
      const type = file.endsWith('.css') ? 'text/css' : 'text/javascript';
      return route.fulfill({ contentType: type, body: fs.readFileSync(file) });
    }
    return route.fulfill({ status: 404, body: '' });
  });
  await page.goto('http://esm.test/page');
  if (entry) await page.waitForFunction(() => window.yona && yona.esm && yona.esm.ready === true, null, { timeout: 5000 });
  page.closeAll = () => ctx.close();
  return page;
}

import assert from 'node:assert/strict';
import path from 'node:path';
import { pageWith, ROOT } from './harness.mjs';

// 상단 바 배치 시험이다. 컴파일된 실제 CSS(`./gradlew compileSass`가 만드는 build/generated/sass)를 불러 요소의 위치와 세로 중심을 잰다.
// 맨 왼쪽 햄버거는 맥락 사이드바가 있는 화면에서는 넓은 폭에서 사이드바를 접고 펴고 좁은 폭에서 서랍을 연다. 사이드바가 없는 화면에서는 v1.6의 패널(즐겨찾기, 프로젝트, 최근 이슈)을 덮어서 연다.
// 사이드바 맨 아래의 접기 단추는 없다. 누를 때의 동작은 shellshortcuts.test.mjs가 시험한다.
// 햄버거가 로고, 검색창과 같은 가운데 선에 놓이는지(A-480, 선생님 지적: 세로 정렬이 다른 항목과 달랐다), 로고보다 왼쪽인지,
// 사이드바가 없는 화면에서도 보이는지 확인한다. 모든 항목이 한 줄에 남는지는 stylefit.test.mjs가 폭마다 잰다.
const CSS = path.join(ROOT, 'build/generated/sass/static/assets/stylesheets');

const HAMBURGER = '<svg width="18" height="14" viewBox="0 0 18 14" aria-hidden="true"><path d="M0 1h18M0 7h18M0 13h18" stroke="currentColor" stroke-width="2" fill="none"/></svg>';

const bar = (withSidebar) => `<div id="main" class="main"><header class="gnb-outer"><div class="gnb-inner">
  <ul class="gnb-nav">
    <li class="gnb-switcher"><button type="button" class="shell-switcher-btn" data-shell-switcher aria-label="사이드바">${HAMBURGER}</button></li>
    <li><a href="/" class="logo logo-letter">Y</a></li>
    <li class="gnb-projects"><a href="/projects">전체 목록</a></li>
    <li class="divider"></li>
    <li class="gnb-feedback"><a href="https://example.com" target="_blank">개발팀에게 문의하기</a></li>
    <li><form class="gnb-search-form"><div class="search-box"><input type="text" name="keyword"><button type="submit"><i class="yobicon-search"></i></button></div></form></li>
  </ul>
  <ul class="gnb-usermenu" style="width:222px;height:40px"><li class="gnb-usermenu-item"><a href="#" class="user-item-btn">내 이슈</a></li></ul>
</div></header>
${withSidebar ? '<div class="page-wrap-outer"><div class="shell"><nav class="shell-sidebar offcanvas-lg offcanvas-start" id="shellSidebar"><div class="offcanvas-body">메뉴</div></nav><div class="shell-main">본문</div></div></div>' : '<div class="page-wrap-outer">사이드바 없는 화면</div>'}
</div>`;

async function open(width, withSidebar = true) {
  const page = await pageWith({ html: bar(withSidebar), stubs: false });
  await page.setViewportSize({ width, height: 700 });
  for (const css of ['bootstrap.css', 'usermenu.css', 'yobi.css']) await page.addStyleTag({ path: path.join(CSS, css) });
  return page;
}

/** 요소의 세로 중심(문서 좌표)과 가로 위치 */
const center = (page, selector) => page.evaluate((s) => {
  const r = document.querySelector(s).getBoundingClientRect();
  return { y: r.top + r.height / 2, left: r.left, right: r.right, width: r.width };
}, selector);

/** 로그인하지 않은 방문자의 상단 바를 열어 햄버거가 보이는지 돌려준다. */
const visitorSeesHamburger = async (width, withSidebar) => {
  const page = await open(width, withSidebar);
  await page.evaluate(() => document.querySelector('.gnb-switcher').classList.add('gnb-switcher-visitor'));
  return page.evaluate(() => document.querySelector('.shell-switcher-btn').getBoundingClientRect().width > 0);
};

// 방문자의 햄버거는 열 사이드바가 있는 화면에서만 보인다(A-682).
const visitorTests = [360, 832, 1280].map((width) => ({
  name: `방문자의 햄버거는 사이드바가 있는 화면에서만 보인다(폭 ${width})`,
  async run() {
    assert.equal(await visitorSeesHamburger(width, true), true);
    assert.equal(await visitorSeesHamburger(width, false), false);
  },
}));

export const tests = [...visitorTests, ...[1280, 420].flatMap((width) => [
  {
    name: `햄버거의 세로 중심은 로고, 검색창, 상단 바와 같다(폭 ${width})`,
    async run() {
      const page = await open(width);
      const barBox = await center(page, '.gnb-outer');
      const b = await center(page, '.shell-switcher-btn');
      const logo = await center(page, '.gnb-nav .logo');
      const near = (x, y, label) => assert.ok(Math.abs(x - y) <= 1, `${label}: 햄버거 ${x}, 기준 ${y}`);
      near(b.y, logo.y, '로고');
      near(b.y, barBox.y, '상단 바');
      // 폰 폭에서는 검색창이 숨겨지므로(display: none) 보일 때만 견준다
      if (await page.isVisible('.gnb-search-form')) near(b.y, (await center(page, '.gnb-search-form')).y, '검색창');
    },
  },
  {
    name: `햄버거는 로고보다 왼쪽에 있고 겹치지 않는다(폭 ${width})`,
    async run() {
      const page = await open(width);
      const b = await center(page, '.shell-switcher-btn'); const logo = await center(page, '.gnb-nav .logo');
      assert.ok(b.right <= logo.left + 0.5, `햄버거 오른쪽 ${b.right}, 로고 왼쪽 ${logo.left}`);
    },
  },
]),
{
  name: '햄버거는 사이드바가 있든 없든 모든 폭에서 보인다(넓은 폭에서는 접기, 좁은 폭에서는 서랍, 사이드바가 없으면 덮는 패널)',
  async run() {
    for (const [width, withSidebar] of [[1280, true], [1280, false], [700, true], [700, false]]) {
      const page = await open(width, withSidebar);
      assert.equal(await page.isVisible('.shell-switcher-btn'), true, `폭 ${width}, 사이드바 ${withSidebar}`);
    }
  },
}];

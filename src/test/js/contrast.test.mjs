// 글자와 아이콘의 색이 바탕과 충분히 구별되는지 컴파일된 실제 CSS로 명암비를 계산하는 시험이다(WCAG 2.1 AA, `./gradlew compileSass`가 필요하다).
// 작은 글자는 4.5:1, 큰 글자(24px 이상, 굵으면 18.66px 이상)와 아이콘 같은 조작 요소는 3:1 이상이어야 한다. 새 자리는 `ROWS`에 한 줄로 더한다.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { launch, ROOT } from './harness.mjs';

const CSS = path.join(ROOT, 'build/generated/sass/static/assets/stylesheets');
const TEXT = 4.5, ICON = 3;

const comment = (inner) => `<div class="board-comment-wrap"><ul class="comments"><li class="comment"><div class="media-body"><div class="meta-info">${inner}</div></div></li></ul></div>`;
const event = (inner) => `<div class="board-comment-wrap"><ul class="comments"><li class="event">${inner}</li></ul></div>`;
const stream = (inner) => `<div class="content-container"><div class="main-stream"><ul class="activity-streams"><li class="notification-stream">${inner}</li></ul></div></div>`;
const desc = (inner) => stream(`<div class="stream-desc"><div class="stream-info">${inner}</div></div>`);
const project = (inner) => `<ul class="all-projects"><li class="project"><div class="info-wrap">${inner}</div></li></ul>`;
const framed = (inner) => `<div id="sidebar" class="sidebar">${inner}</div>`;
const alert = (kind) => `<div class="pullRequest-stateInfo"><div class="alert alert-${kind} p">안내</div></div>`;

/** 지적 번호(A-763은 `decisions.md`), 자리, 마크업, 최소 비율의 차례이다. `.p`를 붙인 요소를 재고, 네 번째 값이 최소 비율이다. */
export const ROWS = [
  ...['open', 'closed', 'rejected', 'merged', 'conflict'].map((s) => ['1-14', `제목 줄의 상태 배지 ${s}`, `<div class="board-header"><div class="title"><span class="badge rounded-pill badge-issue-${s} p">상태</span></div></div>`, TEXT]),
  ...['open', 'closed', 'rejected', 'merged', 'changed', 'conflict', 'resolved', 'milestone-changed', 'review-approved', 'review-changes_requested', 'review-commented', 'review-dismissed', 'review-notice'].map((s) => ['1-14', `활동 기록의 상태 ${s}`, event(`<span class="state ${s} p">상태</span>`), TEXT]),
  ...['open', 'closed', 'rejected', 'merged', 'conflict'].map((s) => ['1-14', `상태 표시(.state) ${s}`, `<span class="state ${s} p">상태</span>`, TEXT]),
  ['1-15', '멤버 목록의 아이디', '<ul class="members project"><li class="member"><div class="member-id p">@admin</div></li></ul>', TEXT],
  ['1-15', '멤버 목록의 GUEST', '<ul class="members project"><li class="member"><span class="guest p">GUEST</span></li></ul>', TEXT],
  ['1-16', '프로젝트 목록의 설명', project('<div class="desc p">설명</div>'), TEXT],
  ['1-17', '알림의 시각과 아이디', desc('<div class="meta p">3일 전</div>'), TEXT],
  ['1-17', '알림의 제목', desc('<div class="title p">제목</div>'), TEXT],
  ['1-17', '알림의 본문', desc('<div class="message-wrap p">본문</div>'), TEXT],
  ['1-17', '알림의 Edit 표시', stream('<span class="stream-type updated p">Edit</span>'), TEXT],
  ['1-17', '알림의 더 보기 표시', stream('<span class="more p">…</span>'), TEXT],
  ...['open', 'closed', 'changed', 'rejected', 'warning', 'merged', 'info', ''].map((s) => ['1-17', `알림의 종류 아이콘 ${s || '기본'}`, stream(`<i class="stream-type ${s} p">i</i>`), ICON]),
  ...['success', 'danger', 'warning', 'info'].map((s) => ['1-18', `코드 주고받기의 상태 안내 ${s}`, alert(s), TEXT]),
  ...['branch', 'tag', ''].map((s) => ['1-19', `브랜치 선택의 표시 ${s || '기본'}`, `<span class="branch-label ${s} p">branch</span>`, TEXT]),
  ['1-20', '활동 기록의 시각', event('<span class="date p">3일 전</span>'), TEXT],
  ['1-20', '활동 기록의 덧붙인 글', event('<em class="p">글</em>'), TEXT],
  ...['sharer-added', 'sharer-deleted', 'label-added', 'label-deleted'].map((s) => ['1-20', `활동 기록의 ${s}`, event(`<span class="state ${s} p">상태</span>`), TEXT]),
  ['1-21', '커밋 이력의 커밋 번호', '<div class="code-browse-wrap"><div class="commit-wrap"><table class="code-table commits"><tbody class="tbody"><tr><td class="commit-id"><a class="p" href="#">0123456</a></td></tr></tbody></table></div></div>', TEXT],
  ['1-21', '커밋 화면의 시각', '<div class="code-browse-wrap"><div class="commitInfo"><span class="ago p">3일 전</span></div></div>', TEXT],
  ['1-21', '커밋 화면의 커밋 번호', '<div class="code-browse-wrap"><strong class="commitId p">@0123</strong></div>', TEXT],
  ['1-21', '활동 기록의 커밋 번호', event('<ul class="commit-list"><li class="commit-info"><span class="commit-id p">0123</span></li></ul>'), TEXT],
  ['1-22', '이슈와 게시글 목록의 보조 글자', '<div class="post-item"><div class="infos p">3일 전</div></div>', TEXT],
  ['1-22', '이슈와 게시글 목록의 글 번호', '<ul class="post-list-wrap"><li class="post-item"><div class="title-wrap"><span class="post-id p">12</span></div></li></ul>', TEXT],
  ['1-22', '프로젝트 목록의 소유자', project('<div class="header"><span class="owner-name-small p">acme</span></div>'), TEXT],
  ['1-22', '프로젝트 목록의 이름표', project('<div class="name-tag p">표</div>'), TEXT],
  ['1-22', '제목 줄의 작성 시각', '<div class="board-header"><div class="title"><span class="date p">3일 전</span></div></div>', TEXT],
  ['1-22', '제목 줄의 글 번호', '<div class="board-header"><div class="title"><span class="board-id p">5</span></div></div>', TEXT],
  ['1-23', '이슈 보기의 동작 아이콘', '<div class="board-actrow"><button type="button" class="icon p">i</button></div>', ICON],
  ['1-23', '이슈 보기의 추천 아이콘', '<div class="vote-wrap"><button type="button" class="btn-transparent"><span class="heart p"><i class="yobicon-hearts"></i></span></button></div>', ICON],
  ['1-23', '댓글의 동작 아이콘', comment('<span class="act-row"><i class="p">i</i></span>'), ICON],
  ['1-23', '댓글의 시각', comment('<a class="ago p" href="#">3일 전</a>'), TEXT],
  ['1-30', '로그인 제목의 사이트 이름', '<div class="page"><div class="tag-line-wrap"><h1 class="title"><span class="highlight p">Yona</span></h1></div></div>', TEXT],
  ['1-30', '첫 화면의 특징 아이콘', '<div class="feature"><ul class="feature-wrap"><li class="feature"><div class="feature-image p">i</div></li></ul></div>', ICON],
  ['2-10', '본문의 멘션', '<a class="user-link" href="#"><span class="p">@admin</span></a>', TEXT],
  ['2-10', '나를 부른 멘션', '<a class="user-link me" href="#"><span class="p">@me</span></a>', TEXT],
  ['2-10', '댓글 입력란의 알림 받는 사람', '<div class="notification-receiver"><div class="notification-receiver-list"><span class="p">admin</span></div></div>', TEXT],
  ['2-10', '댓글 색인에서 나를 부른 댓글', '<div class="index-comment mentioned p">댓글</div>', TEXT],
  ['2-11', '브랜치 목록의 이름', '<div class="branch-list-wrap"><table><tbody><tr><td class="branchName"><a class="p" href="#">master</a></td></tr></tbody></table></div>', TEXT],
  ['2-11', '커밋 번호', '<span class="commit-id p">0123</span>', TEXT],
  ['2-11', '댓글의 [Link]', '<span class="share-link p">[Link]</span>', TEXT],
  ['2-12', '하위 이슈의 시각', '<div class="subtasks"><div class="child-issues"><div class="child-issues"><div class="child-issue"><span class="child-issue-date p">3일 전</span></div></div></div></div>', TEXT],
  ...['open', 'closed'].map((s) => ['1-14', `부모 이슈의 상태 ${s}`, `<div class="subtasks"><div class="child-issues"><div class="parent-issue"><span class="parent-issue-state ${s} p">상태</span></div></div></div>`, TEXT]),
  ['2-12', '부모 이슈의 진행 개수', '<div class="subtasks"><div class="child-issues"><div class="parent-issue"><span class="p">1/3</span></div></div></div>', TEXT],
  ['2-11', '코드 주고받기의 브랜치 이름', '<div class="pullRequest-branchInfo"><code><a class="p" href="#">acme</a></code></div>', TEXT],
  ['2-11', '기본 브랜치 표시', '<div class="branch-list-wrap"><table><tbody><tr><td class="branchName"><span class="headBranch p">기본</span></td></tr></tbody></table></div>', TEXT],
  ['1-21', '커밋 이력의 머리글', '<div class="code-browse-wrap"><table class="code-table"><thead class="thead"><tr><td class="commit-id"><strong class="p">@</strong></td></tr></thead></table></div>', TEXT],
  ['2-12', '검색 결과의 정보 줄', '<div class="search-list-wrap"><div class="search-meta-info p">3일 전</div></div>', TEXT],
  ['2-12', '사이트 관리 목록의 아이디', '<div class="site-setting-wrap"><div class="user-list-wrap"><span class="user-id p">admin</span></div></div>', TEXT],
  ['2-12', '첨부 파일', '<div class="attach p">파일</div>', TEXT],
  ['2-12', '검색 결과 없음의 안내', '<div class="search-result-wrap"><div class="empty-result"><p class="empty-result-hint p">안내</p></div></div>', TEXT],
  ['2-12', 'LFS 잠금 없음', '<div class="lfs-locks-card"><div class="empty p">없음</div></div>', TEXT],
  ...['', 'add', 'remove'].map((s) => ['2-12', `비교 표의 줄 번호 ${s || '그대로'}`, `<div class="diff-body"><div class="diff-partial-outer"><div class="diff-partial-inner"><div class="diff-partial-code"><table class="diff-container"><tbody><tr class="${s}"><td class="linenum p">1</td></tr></tbody></table></div></div></div></div>`, TEXT]),
  ['3-08', '알림 설정 스위치 On', '<div class="has-switch"><span class="switch-left p">On</span></div>', TEXT],
  ['3-08', '알림 설정 스위치 Off', '<div class="has-switch"><span class="switch-right p">Off</span></div>', TEXT],
  ['3-09', '빠른 필터에서 고른 항목', '<ul class="lst-stacked"><li class="active p">열린 이슈</li></ul>', TEXT],
  ['3-10', '드롭다운에서 초점을 받은 항목', '<ul class="dropdown-menu show"><li><a href="#" class="dropdown-item p" data-focus>항목</a></li></ul>', TEXT],
  ['3-10', '드롭다운에서 고른 항목', '<ul class="dropdown-menu show"><li class="active"><a href="#" class="dropdown-item p">항목</a></li></ul>', TEXT],
  ['3-11', '프로젝트 라벨', '<span class="project-label p">kotlin</span>', TEXT],
  ['3-12', '임시 저장 안내', '<ul class="nav nav-tabs small"><li class="editor-notice-label"><span class="saved p">저장</span></li></ul>', TEXT],
  ['3-13', '본문의 취소선', '<div class="markdown-wrap"><del class="p">옛 글</del></div>', TEXT],
  ['3-14', '닫힌 이슈의 마감일', '<span class="darkgray-txt p">12월 1일</span>', TEXT],
  ['3-15', '코드 댓글의 아이콘 단추', '<button type="button" class="btn-icon-close p">i</button>', ICON],
  ['3-16', '본문의 링크', '<div class="markdown-wrap"><a class="p" href="#">링크</a></div>', TEXT],
  ['3-16', '본문의 인용문', '<div class="markdown-wrap"><blockquote class="p">인용</blockquote></div>', TEXT],
  ['3-18', '브레드크럼의 현재 항목', '<ol class="breadcrumb"><li class="breadcrumb-item active p">지금</li></ol>', TEXT],
  ['3-19', '선택 상자의 안내', '<div class="select2-dropdown"><ul class="select2-results__options"><li class="select2-results__option select2-results__message p">없음</li></ul></div>', TEXT],
  ['3-20', '옮기기 화면의 안내 링크', '<div class="source-destination"><div class="status"><div class="caution"><a class="p" href="#">링크</a></div></div></div>', TEXT],
  ['3-20', '옮기기 화면의 부가 정보', '<div class="source-destination"><div class="metainfo-sm p">3명</div></div>', TEXT],
  ['3-23', '바로가기의 그룹 이름', '<div class="user-project-list"><div class="project-item"><div class="project-name org-name p">acme</div></div></div>', TEXT],
  ['A-763', '사이드바에서 고른 홈', '<nav class="shell-sidebar"><div class="shell-sidebar-switch"><button type="button" role="tab" aria-selected="true" class="p">홈</button></div></nav>', TEXT],
  ['A-763', '설정 사이드바의 돌아가기', '<nav class="shell-sidebar" style="background:#f8f9fa"><a class="shell-sidebar-back p" href="#">돌아가기</a></nav>', TEXT],
  ['A-763', '고른 정렬', '<div class="filter-wrap"><div class="filters"><a class="filter active p" href="#">날짜순</a></div></div>', TEXT],
  ['A-763', '검색 결과의 수', '<div class="search-box-wrap"><h3 class="search-result-title"><strong class="p">3</strong></h3></div>', TEXT],
  ['A-763', '단축키 안내 같은 회색 단추', '<button type="button" class="ybtn ybtn-inverse p">안내</button>', TEXT],
  ['A-763', '제목 옆의 끈 별', '<div style="background:#f2f2f2"><span class="favorite-issue"><i class="star p">star</i></span></div>', ICON],
  ['A-763', '위험 구역의 안내', '<div class="cu-desc"><strong class="notice p">안내</strong></div>', TEXT],
  ['A-763', '아래로 이동하는 단추', '<div class="jq-bottom jq-big p">▼</div>', ICON],
  ['A-763', '고정 사이드바에서 고른 탭', framed('<ul class="nav nav-tabs"><li><a class="nav-link active p" href="#">그룹</a></li></ul>'), TEXT],
  ['A-763', '고정 사이드바의 그룹 이름', framed('<div class="user-project-list"><div class="project-item"><div class="project-name org-name p">acme</div></div></div>'), TEXT],
  ['A-763', '고정 사이드바의 소유자', framed('<div class="user-project-list"><div class="project-item"><span class="project-owner p">acme</span></div></div>'), TEXT],
  ['A-763', '고정 사이드바의 이슈 앞 글자', framed('<div class="user-project-list"><span class="issue-title-start p">web</span></div>'), TEXT],
  ['A-763', '고정 사이드바의 사용자 메뉴', framed('<div class="user-menu-wrap p">메뉴</div>'), TEXT],
  ['A-763', '지금 보는 하위 이슈의 시각', '<div class="subtasks"><div class="child-issues"><div class="child-issues"><div class="child-issue selected-child"><span class="child-issue-date p">3일 전</span></div></div></div></div>', TEXT],
  ['A-763', '프로젝트 이력의 번호', '<div class="content-container"><div class="main-stream"><ul class="activity-streams"><li class="activity-stream"><div class="activity-desc"><div class="header-text"><div class="whereis"><a class="where p" href="#">#1</a></div></div></div></li></ul></div></div>', TEXT],
  ['A-763', '위키 비교의 구간 줄', '<div class="wiki-wrap"><div class="wiki-diff"><div class="diff-hunk p">@@ -1 +1 @@</div></div></div>', TEXT],
  ['A-763', '사용자 화면의 손님 표시', '<div class="user-info-box"><div class="guest-user p">GUEST</div></div>', TEXT],
  ...['open', 'closed'].map((s) => ['A-763', `본문의 이슈 상태 ${s}`, `<span class="issue-state ${s} p">상태</span>`, TEXT]),
  ['A-763', '전체 쪽수', '<div class="page-navigation-wrap"><ul class="page-nums"><li class="page-num p">3</li></ul></div>', TEXT],
  ['A-763', '모두 끝낸 하위 이슈', '<span class="txt-green p">3/3</span>', TEXT],
  ['A-763', '초안 번호', '<span class="draft-number p">초안</span>', TEXT],
  ['A-763', '이슈 제목 앞의 subtask', '<div style="background:#f2f2f2"><span class="subtask-mark p">subtask</span></div>', TEXT],
  ['A-763', '내가 리뷰한 수', '<div class="post-item"><div class="infos"><span class="infos-item over p">2</span></div></div>', TEXT],
  ['A-763', '사이트 관리의 테두리 단추', '<div class="site-setting-wrap"><button type="button" class="btn btn-outline-secondary p">단추</button></div>', TEXT],
  ['A-763', '비밀번호 초기화 단추', '<div class="user-screen"><button type="button" class="pw-reset-btn p">초기화</button></div>', TEXT],
  ['A-763', '지난 코드 표시', '<div class="review-card"><span class="outdated-label p">지난 코드</span></div>', TEXT],
  ['A-763', '알림 없음 안내', '<div class="content-container"><div class="main-stream"><ul class="activity-streams"><li class="warning-none p">없음</li></ul></div></div>', TEXT],
  ['A-763', 'OAuth 앱의 종류', '<div class="user-screen"><span class="item-card-type p">공개</span></div>', TEXT],
  ['A-763', '코드 비교의 번호', '<div class="compare-range"><span class="compare-id p">0123</span></div>', TEXT],
  ['A-763', 'SSO 요약의 켜짐', '<div class="site-setting-wrap"><ul class="sso-summary"><li data-state="on"><span class="p">켜짐</span></li></ul></div>', TEXT],
  ['A-763', '그룹 표지', '<span class="group-title-head p">그룹</span>', TEXT],
  ['A-763', '새로 고침 링크', '<a class="reload-page-link p" href="#">새로 고침</a>', TEXT],
];

/** 요소의 글자색과 그 뒤의 바탕색을 투명도까지 겹쳐 구하고 명암비를 돌려준다. */
const measure = () => {
  const parse = (c) => { const m = c.match(/[\d.]+/g).map(Number); return c.startsWith('color(srgb') ? [m[0] * 255, m[1] * 255, m[2] * 255, m[3] ?? 1] : [m[0], m[1], m[2], m[3] ?? 1]; };
  const over = (f, b) => [0, 1, 2].map((i) => f[i] * f[3] + b[i] * (1 - f[3]));
  const lum = (c) => { const [r, g, b] = c.map((v) => { v /= 255; return v <= 0.03928 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4; }); return 0.2126 * r + 0.7152 * g + 0.0722 * b; };
  const hex = (c) => '#' + c.map((v) => Math.round(v).toString(16).padStart(2, '0')).join('').toUpperCase();
  const e = document.querySelector('.p'); if (e.hasAttribute('data-focus')) e.focus();
  const chain = []; for (let n = e; n; n = n.parentElement) chain.unshift(n);
  let bg = [255, 255, 255];
  for (const n of chain) { const s = getComputedStyle(n), o = Number(s.opacity), c = parse(s.backgroundColor); bg = over([c[0], c[1], c[2], c[3] * o], bg); }
  const s = getComputedStyle(e), f = parse(s.color), o = chain.reduce((v, n) => v * Number(getComputedStyle(n).opacity), 1), fg = over([f[0], f[1], f[2], f[3] * o], bg);
  const [a, b] = [lum(fg), lum(bg)].sort((x, y) => y - x);
  // 색을 정하는 규칙이 이 요소나 색을 물려주는 바로 위 요소에 걸리는가. 없어진 클래스를 재면 기본 글자색이라 언제나 통과한다. Bootstrap(첫 번째)이 `body`나 `a`처럼 요소에 주는 기본색은 세지 않는다
  const rules = [...document.styleSheets].flatMap((sheet, i) => [...sheet.cssRules].filter((r) => i > 0 || /[.#]/.test(r.selectorText || ''))).flatMap((r) => (r.selectorText ? [r] : [...(r.cssRules || [])])).filter((r) => r.selectorText && (r.style.color || r.style.backgroundColor || r.style.background));
  const styled = [e, e.parentElement].some((n) => rules.some((r) => { try { return n.matches(r.selectorText); } catch { return false; } }));
  return { styled, fg: hex(fg), bg: hex(bg), ratio: Math.floor((a + 0.05) / (b + 0.05) * 100) / 100 };
};

/** [cssDir]의 스타일로 한 자리를 잰다. 바꾸기 전후를 비교하는 표를 만들 때도 쓴다. */
export async function contrastOf(html, cssDir = CSS) {
  const page = await (await launch()).newPage({ viewport: { width: 1360, height: 800 } });
  try {
    await page.setContent(`<!doctype html><html><head><meta charset="utf-8">${['bootstrap.css', 'usermenu.css', 'yobi.css'].map((f) => `<style>${fs.readFileSync(path.join(cssDir, f), 'utf8')}</style>`).join('')}<style>*{transition:none!important}</style></head><body>${html}</body></html>`);
    return await page.evaluate(measure);
  } finally { await page.close(); }
}

export const tests = ROWS.map(([id, what, html, min]) => ({ name: `${id} ${what}의 명암비는 ${min}:1 이상이다`, run: async () => {
  const r = await contrastOf(html);
  assert.ok(r.styled, '색을 정하는 규칙이 걸리지 않는다. 클래스나 감싼 틀이 화면과 다르다');
  assert.ok(r.ratio >= min, `글자 ${r.fg}, 바탕 ${r.bg}, ${r.ratio}:1`);
} }));

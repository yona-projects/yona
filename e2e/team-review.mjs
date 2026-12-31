// 풀 리퀘스트의 리뷰를 팀에 요청하고, 구성원 한 명이 리뷰하면 채워지고, 팀을 볼 수 없는 사람에게는 이름만 보이는지 확인한다(X-44 T6, yona-v2-wiki/architecture/team-stage-6.md 6.2절).
// 한 장면에 되는 사람과 안 되는 사람을 함께 둔다. 팀은 화면으로 만든다.
//
// 실행: node e2e/team-review.mjs --jar <jar> [--out 캡처 폴더] [--port 19327]
// 하나라도 어긋나면 종료 코드 1이다.
import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { chromium } from 'playwright';
import { startServer } from './lib/server.mjs';
import { Session } from './lib/http.mjs';

const option = (name, fallback) => { const i = process.argv.indexOf(`--${name}`); return i < 0 ? fallback : process.argv[i + 1]; };
const out = resolve(option('out', 'report/team-review')); mkdirSync(out, { recursive: true });
const dataDir = mkdtempSync(join(tmpdir(), 'yona-team-review-'));
const server = await startServer({ port: Number(option('port', 19327)), dataDir, jar: option('jar', null), extraArgs: ['--yona.smtp.mock=true'], sharedDb: true });
const browser = await chromium.launch();
let failed = 0;

try {
  // --- 자료: boss가 관리하는 비공개 secret과 공개 open. 디자인 팀에 crew(읽을 수 있다)와 plain(읽을 수 없다)이 있고, late는 읽을 수 있지만 디자인 팀에 없다
  const people = ['boss', 'crew', 'plain', 'late', 'stranger', 'guest'];
  for (const id of people) await new Session(server.base).signup(id, `Name ${id}`, `${id}@example.com`);
  const sessions = {}; for (const id of people) { sessions[id] = await new Session(server.base).login(id); await sessions[id].deviceToken(); }
  const boss = sessions.boss; await boss.api('POST', '/orgs', { name: 'acme' });
  for (const id of ['crew', 'plain', 'late']) await boss.api('POST', '/orgs/acme/members', { loginId: id, role: 'member' });
  const git = (cwd, ...args) => execFileSync('git', ['-c', 'credential.helper=', '-c', 'user.email=s@example.com', '-c', 'user.name=S', ...args], { cwd, stdio: 'pipe', env: { ...process.env, GIT_TERMINAL_PROMPT: '0' } });
  /** [owner]의 프로젝트에 master와 바꾼 브랜치를 올린다. */
  const push = (id, path, base, branch = 'feature') => {
    const dir = mkdtempSync(join(tmpdir(), 'yona-team-review-git-')); const remote = `http://${id}:${sessions[id].token}@${server.base.slice(7)}/${path}`;
    if (base) { git(dir, 'init', '-q', '-b', 'master'); writeFileSync(join(dir, 'a.txt'), '1\n'); git(dir, 'add', '.'); git(dir, 'commit', '-qm', 'first'); git(dir, 'push', '-q', remote, 'master'); } else { git(dir, 'clone', '-q', remote, '.'); }
    git(dir, 'checkout', '-qb', branch); writeFileSync(join(dir, 'a.txt'), `${id}\n`); git(dir, 'commit', '-qam', `change by ${id}`); git(dir, 'push', '-q', remote, branch); rmSync(dir, { recursive: true, force: true });
  };
  for (const [name, scope] of [['secret', 'PRIVATE'], ['open', 'PUBLIC']]) { await boss.api('POST', '/orgs/acme/projects', { name, scope, vcs: 'GIT' }); push('boss', `acme/${name}`, true); await boss.api('POST', `/owners/acme/projects/${name}/pullrequests`, { title: `${name} 요청`, body: '본문', fromBranch: 'feature', toBranch: 'master' }); }
  for (const id of ['crew', 'late']) await boss.api('POST', '/owners/acme/projects/secret/members', { loginId: id, role: 'member' });
  await boss.api('POST', '/owners/acme/projects/open/members', { loginId: 'guest', role: 'member' }); // guest는 조직 밖의 프로젝트 구성원이다
  await sessions.stranger.api('POST', '/owners/acme/projects/open/forks', {}); push('stranger', 'stranger/open', false, 'outside');
  await sessions.stranger.api('POST', '/owners/acme/projects/open/pullrequests', { title: '밖에서 온 요청', body: '본문', fromProject: { owner: 'stranger', name: 'open' }, fromBranch: 'outside', toBranch: 'master' });

  const pages = {};
  for (const id of people) { const c = await browser.newContext({ viewport: { width: 1280, height: 1000 }, locale: 'ko-KR', baseURL: server.base }); await c.addCookies(sessions[id].playwrightCookies()); pages[id] = await c.newPage(); pages[id].setDefaultTimeout(8000); }
  const go = async (id, path) => (await pages[id].goto(path, { waitUntil: 'networkidle' })).status();
  const press = async (id, selector) => { await Promise.all([pages[id].waitForNavigation({ waitUntil: 'networkidle' }), pages[id].locator(selector).first().click()]); };
  await go('boss', '/organizations/acme/teamform'); await pages.boss.locator('#team-form [name=name]').fill('디자인'); await press('boss', '#team-form button[type=submit]');
  for (const id of ['crew', 'plain']) { await pages.boss.locator('#team-add-member .select2-selection').click(); await pages.boss.locator('.select2-results__option', { hasText: `Name ${id}` }).first().click(); await press('boss', '#team-add-member button[type=submit]'); }

  const PENDING = '#review-area .reviewer-row.pending[data-login-id="acme/디자인"]'; const count = (id, selector) => pages[id].locator(selector).count();
  /** 리뷰어 칸에서 [text]를 검색해 나온 것이다. */
  const search = async (id, text) => { await pages[id].locator('#review-request + .select2 .select2-selection').click(); await pages[id].locator('.select2-search__field').last().fill(text); await pages[id].waitForTimeout(1200); return pages[id].locator('.select2-results__option'); };
  const requestTeam = async (id) => { const found = await search(id, '디자'); await found.filter({ hasText: 'acme/디자인' }).first().click(); await pages[id].waitForTimeout(1500); };
  const review = async (id, path) => { await go(id, path); await pages[id].locator('#review-form textarea[name=contents]').fill(`${id}의 의견`); await pages[id].locator('#review-form button[type=submit]').click(); await pages[id].waitForTimeout(1500); };
  const notified = async (mark, ids) => { const result = {}; for (const id of ids) { await go(id, '/'); result[id] = (await pages[id].locator('body').innerText()).includes(mark); } return result; };

  let step = 0;
  /** 장면 하나를 돌리고 [expected]와 견준다. [shown]의 화면을 남긴다. 장면이 오류로 멈춰도 다음 장면을 이어 간다. */
  const scene = async (name, shown, expected, act) => {
    let actual; try { actual = await act(); } catch (e) { actual = `오류: ${String(e.message).split('\n')[0]}`; }
    const ok = JSON.stringify(actual) === JSON.stringify(expected); if (!ok) failed++;
    await pages[shown].screenshot({ path: join(out, `${String(++step).padStart(2, '0')}.png`), fullPage: true }).catch(() => {});
    console.log(`${ok ? '통과' : '실패'}  ${step}. ${name}${ok ? '' : `\n      기대 ${JSON.stringify(expected)}\n      결과 ${JSON.stringify(actual)}`}`);
  };

  const SECRET = '/acme/secret/pullRequest/1'; const REQUESTED = 'acme/디자인에게 풀 리퀘스트 리뷰 요청됨';
  await scene('리뷰어 칸에서 팀을 찾아 요청하면 대기 중이 되고 타임라인에 남으며 볼 수 있는 구성원만 알림을 받는다', 'boss', { pending: 1, kept: 1, timeline: true, notified: { crew: true, plain: false, late: false } }, async () => {
    await go('boss', SECRET); await requestTeam('boss'); const pending = await count('boss', PENDING); const sent = await notified(REQUESTED, ['crew', 'plain', 'late']); await go('boss', SECRET);
    return { pending, kept: await count('boss', PENDING), timeline: (await pages.boss.locator('#comments').innerText()).includes('acme/디자인 팀에 리뷰를 요청했습니다'), notified: sent };
  });
  await scene('목록의 나에게 리뷰 요청됨에 팀 구성원만 그 요청을 본다', 'crew', { crew: true, late: false }, async () => {
    const mine = async (id) => { await go(id, '/acme/secret/pullRequests'); const me = await pages[id].locator('#reviewRequested option').last().getAttribute('value'); await go(id, `/acme/secret/pullRequests?reviewRequestedId=${me}`); return (await count(id, '.shell-main a[href$="/acme/secret/pullRequest/1"]')) > 0; };
    const late = await mine('late'); return { crew: await mine('crew'), late };
  });
  await scene('팀에 없는 사람이 리뷰하면 요청이 남고 팀 구성원이 리뷰하면 채워진다', 'boss', { late: 1, crew: 0 }, async () => {
    await review('late', SECRET); await go('boss', SECRET); const late = await count('boss', PENDING); await review('crew', SECRET); await go('boss', SECRET); return { late, crew: await count('boss', PENDING) };
  });
  await scene('다시 요청하고 취소하면 지워지고 타임라인에 남는다', 'boss', { again: 1, canceled: 0, timeline: true }, async () => {
    await go('boss', SECRET); await requestTeam('boss'); const again = await count('boss', PENDING); await pages.boss.locator(`${PENDING} .review-cancel`).click(); await pages.boss.waitForTimeout(1500);
    return { again, canceled: await count('boss', PENDING), timeline: (await pages.boss.locator('#comments').innerText()).includes('acme/디자인 팀에 보낸 리뷰 요청을 취소했습니다') };
  });
  await scene('조직 밖의 프로젝트 구성원은 후보에서 팀을 찾지 못하고, 조직 밖의 사람은 요청된 팀의 이름만 링크와 취소 단추 없이 본다', 'stranger', { found: [false, true], box: 0, boss: [1, 1, 1], guest: [1, 0, 0], stranger: [1, 0, 0] }, async () => {
    const OPEN = '/acme/open/pullRequest/2'; await go('stranger', OPEN); const box = await count('stranger', '#review-request');
    const finds = async (id, text) => { await go(id, OPEN); return (await (await search(id, text)).allInnerTexts()).join().includes(text); }; const found = [await finds('guest', '디자'), await finds('guest', 'crew')];
    await go('boss', OPEN); await requestTeam('boss'); const seen = async (id) => { await go(id, OPEN); return [await count(id, PENDING), await count(id, `${PENDING} a[href*="/teams/"]`), await count(id, `${PENDING} .review-cancel`)]; }; const own = await seen('boss'); return { found, box, boss: own, guest: await seen('guest'), stranger: await seen('stranger') };
  });
  await scene('받은 리뷰 요청으로 거를 때 팀을 볼 수 없는 사람에게는 팀의 요청이 나오지 않는다', 'stranger', { boss: true, crew: true, stranger: false }, async () => {
    const id = String(server.sql(`select id from n4user where login_id = 'crew'`)[0][0]); const listed = async (who) => { await go(who, `/acme/open/pullRequests?reviewRequestedId=${id}`); return (await count(who, 'a[href$="/acme/open/pullRequest/2"]')) > 0; };
    return { boss: await listed('boss'), crew: await listed('crew'), stranger: await listed('stranger') };
  });
  await scene('프로젝트에 속하지 않아 요청할 수 없는 사람의 판정에는 다시 요청 단추가 없다', 'boss', { stranger: 0, guest: 1 }, async () => {
    for (const id of ['stranger', 'guest']) await review(id, '/acme/open/pullRequest/1'); await go('boss', '/acme/open/pullRequest/1'); const button = (id) => count('boss', `#review-area .reviewer-row[data-login-id="${id}"] button.review-rerequest`); return { stranger: await button('stranger'), guest: await button('guest') };
  });
  console.log(`장면 ${step}개 가운데 ${failed}개가 실패했다`);
} finally { await browser.close(); await server.stop(); rmSync(dataDir, { recursive: true, force: true }); }
process.exit(failed ? 1 : 0);

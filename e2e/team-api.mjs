// 실제 `yona` 명령으로 팀을 만들고 고치고, 그 결과를 브라우저의 화면에서 확인한다(X-44 T7, yona-v2-wiki/architecture/team-stage-7.md 4.2절).
// 한 장면에 되는 사람과 안 되는 사람을 함께 둔다.
//
// 실행: [YONA_CLI_DIR=yona-cli 저장소] node e2e/team-api.mjs --jar <jar> [--out 캡처 폴더] [--port 19328]
// 하나라도 어긋나면 종료 코드 1이다.
import { execFileSync, spawnSync } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { chromium } from 'playwright';
import { ROOT, startServer } from './lib/server.mjs';
import { Session } from './lib/http.mjs';

const option = (name, fallback) => { const i = process.argv.indexOf(`--${name}`); return i < 0 ? fallback : process.argv[i + 1]; };
const out = resolve(option('out', 'report/team-api')); mkdirSync(out, { recursive: true });
const dataDir = mkdtempSync(join(tmpdir(), 'yona-team-api-'));
const cli = join(dataDir, 'yona'); execFileSync('go', ['build', '-o', cli, '.'], { cwd: process.env.YONA_CLI_DIR || join(ROOT, '..', '..', 'yona-cli'), stdio: 'inherit' });
const server = await startServer({ port: Number(option('port', 19328)), dataDir, jar: option('jar', null), extraArgs: ['--yona.smtp.mock=true'] });
const browser = await chromium.launch();
let failed = 0;

try {
  // --- 자료: boss가 조직 관리자이고 비공개 secret과 hidden을 만들었다. lead, crew, plain은 조직 구성원, stranger는 밖의 사람이다
  const people = ['boss', 'lead', 'crew', 'plain', 'stranger'];
  for (const id of people) await new Session(server.base).signup(id, `Name ${id}`, `${id}@example.com`);
  const sessions = {}; for (const id of people) { sessions[id] = await new Session(server.base).login(id); await sessions[id].deviceToken(); }
  const boss = sessions.boss; await boss.api('POST', '/orgs', { name: 'acme' });
  for (const id of ['lead', 'crew', 'plain']) await boss.api('POST', '/orgs/acme/members', { loginId: id, role: 'member' });
  for (const name of ['secret', 'hidden']) await boss.api('POST', '/orgs/acme/projects', { name, scope: 'PRIVATE', vcs: 'GIT' });
  const dir = mkdtempSync(join(tmpdir(), 'yona-team-api-git-')); const git = (...args) => execFileSync('git', ['-c', 'credential.helper=', '-c', 'user.email=s@example.com', '-c', 'user.name=S', ...args], { cwd: dir, stdio: 'pipe', env: { ...process.env, GIT_TERMINAL_PROMPT: '0' } });
  const remote = `http://boss:${boss.token}@${server.base.slice(7)}/acme/secret`; git('init', '-q', '-b', 'master'); writeFileSync(join(dir, 'a.txt'), '1\n'); git('add', '.'); git('commit', '-qm', 'first'); git('push', '-q', remote, 'master'); git('checkout', '-qb', 'feature'); writeFileSync(join(dir, 'a.txt'), '2\n'); git('commit', '-qam', 'second'); git('push', '-q', remote, 'feature'); rmSync(dir, { recursive: true, force: true });
  await boss.api('POST', '/owners/acme/projects/secret/pullrequests', { title: '요청', body: '본문', fromBranch: 'feature', toBranch: 'master' });

  /** [id]의 토큰으로 `yona`를 부른 결과이다. 실패하면 `text`에 오류가 있다. */
  const yona = (id, ...args) => { const r = spawnSync(cli, [...args, '--server', server.base, '--token', sessions[id].token], { encoding: 'utf8', env: { ...process.env, YONA_CLI_CONFIG_DIR: join(dataDir, 'cli') } }); return { ok: r.status === 0, text: r.stdout + r.stderr }; };
  const page = await (async () => { const c = await browser.newContext({ viewport: { width: 1280, height: 900 }, locale: 'ko-KR', baseURL: server.base }); await c.addCookies(boss.playwrightCookies()); const p = await c.newPage(); p.setDefaultTimeout(8000); return p; })();
  const go = async (path) => (await page.goto(path, { waitUntil: 'networkidle' })).status();
  const TEAM = '/organizations/acme/teams/디자인';

  let step = 0;
  /** 장면 하나를 돌리고 [expected]와 견준다. 화면을 남긴다. 장면이 오류로 멈춰도 다음 장면을 이어 간다. */
  const scene = async (name, expected, act) => {
    let actual; try { actual = await act(); } catch (e) { actual = `오류: ${String(e.message).split('\n')[0]}`; }
    const ok = JSON.stringify(actual) === JSON.stringify(expected); if (!ok) failed++;
    await page.screenshot({ path: join(out, `${String(++step).padStart(2, '0')}.png`), fullPage: true }).catch(() => {});
    console.log(`${ok ? '통과' : '실패'}  ${step}. ${name}${ok ? '' : `\n      기대 ${JSON.stringify(expected)}\n      결과 ${JSON.stringify(actual)}`}`);
  };

  await scene('명령으로 만든 팀과 구성원이 화면에 나오고 조직 구성원이 아닌 사람과 밖의 사람은 거절된다', { create: true, add: [true, true], refused: [false, true], outside: false, screen: { lead: '담당자', crew: '담당자', plain: '구성원' }, view: true }, async () => {
    const create = yona('lead', 'team', 'create', 'acme/디자인', '--description', '화면을 만드는 사람들').ok; const add = [yona('lead', 'team', 'member', 'add', 'acme/디자인', 'crew', '--role', 'maintainer').ok, yona('lead', 'team', 'member', 'add', 'acme/디자인', 'plain').ok];
    const refused = yona('lead', 'team', 'member', 'add', 'acme/디자인', 'stranger'); await go(TEAM);
    const screen = Object.fromEntries(await page.locator('#team-members [data-login]').evaluateAll((all) => all.map((e) => [e.dataset.login, e.querySelector('.team-role').textContent.trim()]).sort((a, b) => ['lead', 'crew', 'plain'].indexOf(a[0]) - ['lead', 'crew', 'plain'].indexOf(b[0]))));
    return { create, add, refused: [refused.ok, refused.text.includes('not a member of the organization')], outside: yona('stranger', 'team', 'list', 'acme').ok, screen, view: /crew\s+maintainer/.test(yona('plain', 'team', 'view', 'acme/디자인').text) };
  });
  await scene('명령으로 준 권한이 프로젝트의 팀 화면에 출처와 함께 나오고 관리자가 아니면 거절된다', { refused: [false, false], granted: [true, true], secret: ['WRITE', 1, 1], hidden: ['READ', 0, 1] }, async () => {
    const refused = [yona('lead', 'team', 'project', 'add', 'acme/디자인', 'secret', '--permission', 'write').ok, yona('lead', 'team', 'edit', 'acme/디자인', '--all-projects', 'read').ok];
    const granted = [yona('boss', 'team', 'project', 'add', 'acme/디자인', 'acme/secret', '--permission', 'write').ok, yona('boss', 'team', 'edit', 'acme/디자인', '--all-projects', 'read').ok];
    const access = async (project) => { await go(`/acme/${project}/setting/teams`); const row = page.locator('#project-teams [data-team="디자인"]'); return [await row.getAttribute('data-permission'), await row.locator('.team-source-direct').count(), await row.locator('.team-source-all').count()]; };
    const hidden = await access('hidden'); return { refused, granted, secret: await access('secret'), hidden };
  });
  await scene('명령으로 팀에 리뷰를 요청하고 취소한 것이 풀 리퀘스트 화면에 나온다', { request: true, pending: 1, cancel: true, after: 0 }, async () => {
    const pending = async () => { await go('/acme/secret/pullRequest/1'); return page.locator('#review-area .reviewer-row.pending[data-login-id="acme/디자인"]').count(); };
    const request = yona('boss', 'pr', 'edit', '1', '--repo', 'acme/secret', '--add-reviewer', 'acme/디자인').ok; const waiting = await pending(); const cancel = yona('boss', 'pr', 'edit', '1', '--repo', 'acme/secret', '--remove-reviewer', 'acme/디자인').ok; return { request, pending: waiting, cancel, after: await pending() };
  });
  await scene('저장소 범위가 없는 토큰은 팀의 비공개 프로젝트를 보거나 권한을 바꾸지 못하고 화면의 권한이 그대로이다', { hidden: [true, false], refused: [false, false, false], member: true, secret: 'WRITE', full: [true, 'ADMIN'] }, async () => {
    const full = boss.token; await boss.deviceToken('read:org write:org', 'yona-e2e-narrow'); const view = yona('boss', 'team', 'view', 'acme/디자인'); const refused = [yona('boss', 'team', 'project', 'add', 'acme/디자인', 'secret', '--permission', 'admin').ok, yona('boss', 'team', 'project', 'remove', 'acme/디자인', 'secret').ok, yona('boss', 'team', 'edit', 'acme/디자인', '--all-projects', 'admin').ok]; const member = yona('boss', 'team', 'member', 'add', 'acme/디자인', 'plain').ok; boss.token = full;
    const permission = async () => { await go('/acme/secret/setting/teams'); return page.locator('#project-teams [data-team="디자인"]').getAttribute('data-permission'); }; const secret = await permission();
    return { hidden: [view.ok, view.text.includes('acme/secret')], refused, member, secret, full: [yona('boss', 'team', 'project', 'add', 'acme/디자인', 'secret', '--permission', 'admin').ok, await permission()] };
  });
  await scene('명령의 이름을 잘못 적거나 역할을 비우면 실패로 끝나고 화면의 구성원이 그대로이다', { wrong: [false, false, false], crew: '담당자', warned: true }, async () => {
    const wrong = [yona('lead', 'team', 'member', 'rm', 'acme/디자인', 'crew').ok, yona('lead', 'team', 'member', 'add', 'acme/디자인', 'crew', '--role', '').ok, yona('lead', 'team', 'edit', 'acme/디자인', '--name', 'ux', '--json', '').ok]; await go(TEAM);
    const crew = (await page.locator('#team-members [data-login="crew"] .team-role').textContent()).trim(); const full = boss.token; await boss.deviceToken('read:org', 'yona-e2e-reader'); const warned = yona('boss', 'team', 'view', 'acme/디자인').text.includes('이 토큰으로는 프로젝트가 나오지 않습니다'); boss.token = full; return { wrong, crew, warned };
  });
  await scene('명령이 브라우저로 여는 주소에 화면이 있다', { project: 200, issues: 200, pr: 200, prs: 200 }, async () => {
    const opened = join(dataDir, 'opened'); const opener = join(dataDir, 'opener'); writeFileSync(opener, `#!/bin/sh\nprintf %s "$1" > '${opened}'\n`, { mode: 0o755 }); process.env.BROWSER = opener;
    const visit = async (...args) => { rmSync(opened, { force: true }); const r = yona('boss', ...args, '-R', 'acme/secret'); if (!r.ok) return r.text; for (let i = 0; i < 20 && !existsSync(opened); i++) await page.waitForTimeout(100); return go(readFileSync(opened, 'utf8')); };
    const result = { project: await visit('browse'), issues: await visit('issue', 'list', '--web'), pr: await visit('browse', 'pr', '1'), prs: await visit('pr', 'list', '--web') }; delete process.env.BROWSER; return result;
  });
  await scene('담당자가 아닌 사람은 고치거나 지우지 못하고 관리자가 지우면 화면에서 없어진다', { plain: [false, false], kept: 1, edited: [true, 'ux'], noYes: false, deleted: true, rows: 0 }, async () => {
    const plain = [yona('plain', 'team', 'edit', 'acme/디자인', '--name', 'mine').ok, yona('plain', 'team', 'delete', 'acme/디자인', '--yes').ok]; await go('/organizations/acme/teams'); const kept = await page.locator('#team-list [data-team="디자인"]').count();
    const renamed = yona('lead', 'team', 'edit', 'acme/디자인', '--name', 'ux').ok; await go('/organizations/acme/teams/ux'); const title = (await page.locator('.team-title').innerText()).trim();
    const noYes = yona('boss', 'team', 'delete', 'acme/ux').ok; const deleted = yona('boss', 'team', 'delete', 'acme/ux', '--yes').ok; await go('/organizations/acme/teams'); return { plain, kept, edited: [renamed, title], noYes, deleted, rows: await page.locator('#team-list [data-team]').count() };
  });
  console.log(`장면 ${step}개 가운데 ${failed}개가 실패했다`);
} finally { await browser.close(); await server.stop(); rmSync(dataDir, { recursive: true, force: true }); }
process.exit(failed ? 1 : 0);

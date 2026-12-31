// 읽기 팀이 비공개 프로젝트를 보고 의견을 쓰되 고치지 못하는지, 포크가 원본보다 넓게 공개되지 않는지 확인한다(X-44 T3, yona-v2-wiki/architecture/team-stage-3.md 5.2절).
// 화면을 거치지 않고 정해진 상태에서 시작하려고 팀은 DB에 직접 넣는다. 한 장면에 되는 사람과 안 되는 사람을 함께 둔다.
//
// 실행: node e2e/team-read.mjs --jar <jar> [--out 캡처 폴더] [--port 19324]
// 하나라도 어긋나면 종료 코드 1이다.
import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { chromium } from 'playwright';
import { startServer } from './lib/server.mjs';
import { Session } from './lib/http.mjs';

const option = (name, fallback) => { const i = process.argv.indexOf(`--${name}`); return i < 0 ? fallback : process.argv[i + 1]; };
const out = resolve(option('out', 'report/team-read')); mkdirSync(out, { recursive: true });
const dataDir = mkdtempSync(join(tmpdir(), 'yona-team-read-'));
const server = await startServer({ port: Number(option('port', 19324)), dataDir, jar: option('jar', null), extraArgs: ['--yona.smtp.mock=true'], sharedDb: true });
const browser = await chromium.launch();
let failed = 0;

try {
  // --- 자료: 조직 하나, 프로젝트 셋. boss가 모두 만들었다
  //   reader: secret에 읽기 / plain: 팀이 없는 조직 구성원 / member: vault의 프로젝트 구성원
  const people = ['boss', 'reader', 'plain', 'member'];
  for (const id of people) await new Session(server.base).signup(id, `Name ${id}`, `${id}@example.com`);
  const sessions = {}; for (const id of people) { sessions[id] = await new Session(server.base).login(id); await sessions[id].deviceToken(); }
  const boss = sessions.boss; await boss.api('POST', '/orgs', { name: 'acme' });
  for (const id of people.slice(1)) await boss.api('POST', '/orgs/acme/members', { loginId: id, role: 'member' });
  const git = (cwd, ...args) => execFileSync('git', ['-c', 'credential.helper=', '-c', 'user.email=s@example.com', '-c', 'user.name=S', ...args], { cwd, stdio: 'pipe', env: { ...process.env, GIT_TERMINAL_PROMPT: '0' } });
  const remote = (id, project) => `http://${id}:${sessions[id].token}@${server.base.slice(7)}/acme/${project}`;
  /** [id]가 복제하고 커밋 하나를 올려 본다. 복제와 푸시가 되었는지를 돌려준다. */
  const overGit = (id, project, file = `by-${id}.txt`) => {
    const dir = mkdtempSync(join(tmpdir(), 'yona-team-access-git-')); const result = { clone: false, push: false };
    try { git(dir, 'clone', '-q', remote(id, project), 'work'); result.clone = true; const work = join(dir, 'work'); writeFileSync(join(work, file), id); git(work, 'add', '.'); git(work, 'commit', '-qm', `commit by ${id}`); git(work, 'push', '-q', 'origin', 'HEAD'); result.push = true; }
    catch (e) { if (!/\b403\b|forbidden|denied/i.test(String(e.stderr))) throw e; } finally { rmSync(dir, { recursive: true, force: true }); }
    return result;
  };
  const create = async (name, scope) => {
    await boss.api('POST', '/orgs/acme/projects', { name, scope, vcs: 'GIT' }); const dir = mkdtempSync(join(tmpdir(), 'yona-team-access-seed-'));
    git(dir, 'init', '-q', '-b', 'master'); writeFileSync(join(dir, 'README.md'), `# ${name}\n`); git(dir, 'add', '.'); git(dir, 'commit', '-qm', 'first'); git(dir, 'push', '-q', remote('boss', name), 'master'); rmSync(dir, { recursive: true, force: true });
  };
  await create('secret', 'PRIVATE'); await create('open', 'PUBLIC'); await create('vault', 'PUBLIC');
  await boss.api('POST', '/owners/acme/projects/secret/issues', { issues: [{ title: '읽기 팀이 볼 이슈', body: '본문' }] });
  await boss.api('PATCH', '/owners/acme/projects/vault', { isCodeAccessibleMemberOnly: true }); await boss.api('POST', '/owners/acme/projects/vault/members', { loginId: 'member', role: 'member' });

  const team = (name, id, grants, all = null) => [
    `insert into team(organization_id, name, all_projects_permission, notifications_enabled, created_date) values ((select id from organization where name = 'acme'), '${name}', ${all ? `'${all}'` : 'null'}, true, current_timestamp)`,
    `insert into team_user(team_id, user_id, "ROLE", created_date) values ((select id from team where name = '${name}'), (select id from n4user where login_id = '${id}'), 'MEMBER', current_timestamp)`,
    ...Object.entries(grants).map(([project, permission]) => `insert into team_project(team_id, project_id, permission, created_date) values ((select id from team where name = '${name}'), (select id from project where name = '${project}'), '${permission}', current_timestamp)`)
  ];
  server.sql(team('readers', 'reader', { secret: 'READ' }).join(';'));

  const pages = {};
  for (const id of people) { const c = await browser.newContext({ viewport: { width: 1280, height: 900 }, locale: 'ko-KR', baseURL: server.base }); await c.addCookies(sessions[id].playwrightCookies()); pages[id] = await c.newPage(); pages[id].setDefaultTimeout(8000); }
  const go = async (id, path) => (await pages[id].goto(path, { waitUntil: 'networkidle' })).status();
  const count = (id, selector) => pages[id].locator(selector).count();
  const text = (id) => pages[id].locator('body').innerText();

  const CLOSE = '#dynamic-comment-btn:visible';

  let step = 0;
  /** 장면 하나를 돌리고 [expected]와 견준다. [shown]의 화면을 남긴다. 장면이 오류로 멈춰도 다음 장면을 이어 간다. */
  const scene = async (name, shown, expected, act) => {
    let actual; try { actual = await act(); } catch (e) { actual = `오류: ${String(e.message).split('\n')[0]}`; }
    const ok = JSON.stringify(actual) === JSON.stringify(expected); if (!ok) failed++;
    await pages[shown].screenshot({ path: join(out, `${String(++step).padStart(2, '0')}.png`) }).catch(() => {});
    console.log(`${ok ? '통과' : '실패'}  ${step}. ${name}${ok ? '' : `\n      기대 ${JSON.stringify(expected)}\n      결과 ${JSON.stringify(actual)}`}`);
  };

  await scene('읽기 팀에게 비공개 프로젝트의 홈과 코드가 열리고 설정과 README 수정은 없다. 팀이 없는 사람은 막힌다', 'reader', { home: 200, code: 200, settings: 403, editReadme: 0, plain: 403 }, async () => {
    const plain = await go('plain', '/acme/secret'); const settings = await go('reader', '/acme/secret/settingform'); const code = await go('reader', '/acme/secret/code'); const home = await go('reader', '/acme/secret');
    return { home, code, settings, editReadme: await count('reader', 'a[href*="postform?readme=true"]'), plain };
  });
  await scene('읽기 팀이 이슈에 댓글을 달고 닫기 단추와 일괄 변경은 없다', 'reader', { comment: true, close: 0, mass: 0, bossClose: true }, async () => {
    await go('boss', '/acme/secret/issue/1'); const bossClose = await count('boss', CLOSE) > 0;
    await go('reader', '/acme/secret/issues'); const mass = await count('reader', '#mass-update-form');
    await go('reader', '/acme/secret/issue/1'); const close = await count('reader', CLOSE);
    await pages.reader.locator('#comment-form textarea[name=contents], textarea#editor-contents, textarea[name=contents]').last().fill('읽기 팀의 의견입니다'); await Promise.all([pages.reader.waitForLoadState('networkidle'), pages.reader.locator('#comment-form button[type=submit], form[action$="/comments"] button[type=submit]').first().click()]); await pages.reader.waitForTimeout(1200);
    await go('reader', '/acme/secret/issue/1'); return { comment: (await text('reader')).includes('읽기 팀의 의견입니다'), close, mass, bossClose };
  });
  await scene('읽기 팀은 git으로 받기만 하고 팀이 없는 사람은 받지도 못한다', 'reader', { reader: { clone: true, push: false }, plain: { clone: false, push: false } }, async () => {
    const result = { reader: overGit('reader', 'secret'), plain: overGit('plain', 'secret') }; await go('reader', '/acme/secret/commits'); return result;
  });
  await scene('새 이슈의 담당자를 고를 때 읽기 팀이 나오고 팀이 없는 조직 구성원은 나오지 않는다', 'boss', { boss: true, reader: true, plain: false }, async () => {
    await go('boss', '/acme/secret/issueform'); await pages.boss.locator('#assignee + .select2 .select2-selection').click(); await pages.boss.locator('.select2-results__option', { hasText: 'Name boss' }).first().waitFor();
    const names = (await pages.boss.locator('.select2-results__option').allInnerTexts()).join('\n'); return Object.fromEntries(['boss', 'reader', 'plain'].map((id) => [id, names.includes(`Name ${id}`)]));
  });
  await scene('검색에 비공개 프로젝트의 이슈가 읽기 팀에게만 나온다', 'reader', { reader: true, plain: false }, async () => {
    const seen = async (id) => { await go(id, `/search?keyword=${encodeURIComponent('볼 이슈')}&searchType=issue`); return await count(id, 'a[href*="/acme/secret/issue/1"]') > 0; };
    const plain = await seen('plain'); return { reader: await seen('reader'), plain };
  });
  /** 포크 화면에서 고를 수 있는 공개 범위와 골라져 있는 것이다. */
  const scopes = async (id, path) => { await go(id, path); return [await pages[id].locator('input[name=projectScope]').evaluateAll((all) => all.map((e) => e.value)), await pages[id].locator('input[name=projectScope]:checked').evaluateAll((all) => all.map((e) => e.value))]; };
  const forkAs = async (id, name, scope) => {
    await pages[id].locator('#inputName').fill(name); if (scope) await pages[id].locator(`input[name=projectScope][value=${scope}]`).check(); await pages[id].locator('form[action$="/fork"] button[type=submit]').click();
    await pages[id].waitForURL((u) => u.pathname === `/${id}/${name}`, { timeout: 20000 }); return server.sql(`select project_scope from project where owner = '${id}' and name = '${name}'`)[0][0];
  };
  await scene('비공개 프로젝트의 포크 화면에는 비공개만 있고 공개 프로젝트의 화면은 그대로이다', 'reader', { open: [['PUBLIC', 'PRIVATE'], ['PUBLIC']], secret: [['PRIVATE'], ['PRIVATE']], made: 'PRIVATE' }, async () => {
    const open = await scopes('reader', '/acme/open/newFork'); const secret = await scopes('reader', '/acme/secret/newFork'); await pages.reader.screenshot({ path: join(out, '06-fork-form.png') });
    return { open, secret, made: await forkAs('reader', 'my-secret') };
  });
  await scene('코드를 구성원에게만 연 프로젝트를 공개로 포크해도 남에게는 코드가 막힌다', 'plain', { made: 'PUBLIC', home: 200, plain: 403, member: 200, clone: false }, async () => {
    await go('member', '/acme/vault/newFork'); const made = await forkAs('member', 'my-vault', 'PUBLIC');
    const dir = mkdtempSync(join(tmpdir(), 'yona-team-read-git-')); let clone = true; try { git(dir, 'clone', '-q', remote('plain', 'x').replace('/acme/x', '/member/my-vault'), 'w'); } catch { clone = false; } finally { rmSync(dir, { recursive: true, force: true }); }
    const home = await go('plain', '/member/my-vault'); return { made, home, plain: await go('plain', '/member/my-vault/code'), member: await go('member', '/member/my-vault/code'), clone };
  });
  console.log(`장면 ${step}개 가운데 ${failed}개가 실패했다`);
} finally { await browser.close(); await server.stop(); rmSync(dataDir, { recursive: true, force: true }); }
process.exit(failed ? 1 : 0);

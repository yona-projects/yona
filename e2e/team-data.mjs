// 조직, 프로젝트, 사용자가 바뀔 때 팀의 기록이 함께 정리되는지 지금 있는 화면을 눌러 확인한다(X-44 T1, yona-v2-wiki/architecture/team-stage-1.md 8.3절).
// 화면을 거치지 않고 정해진 상태에서 시작하려고 팀은 DB에 직접 넣고, 누른 뒤의 상태도 DB에서 읽는다.
//
// 실행: node e2e/team-data.mjs --jar <jar> [--out 캡처 폴더] [--port 19320]
// 하나라도 어긋나면 종료 코드 1이다.
import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { chromium } from 'playwright';
import { ADMIN, startServer } from './lib/server.mjs';
import { Session } from './lib/http.mjs';

const option = (name, fallback) => { const i = process.argv.indexOf(`--${name}`); return i < 0 ? fallback : process.argv[i + 1]; };
const out = resolve(option('out', 'report/team-data')); mkdirSync(out, { recursive: true });
const dataDir = mkdtempSync(join(tmpdir(), 'yona-team-data-'));
const server = await startServer({ port: Number(option('port', 19320)), dataDir, jar: option('jar', null), extraArgs: ['--yona.smtp.mock=true'], sharedDb: true });
const browser = await chromium.launch();
let failed = 0;
const same = (a, b) => JSON.stringify(a) === JSON.stringify(b);

try {
  // --- 자료: 조직 둘(acme, solo), 사용자 여섯, 프로젝트 다섯, 팀 셋
  const people = ['boss', 'expelled', 'leaver', 'gone', 'stays', 'receiver'];
  for (const id of people) await new Session(server.base).signup(id, `Name ${id}`, `${id}@example.com`);
  const boss = await new Session(server.base).login('boss'); await boss.deviceToken();
  for (const org of ['acme', 'solo']) await boss.api('POST', '/orgs', { name: org });
  for (const id of ['expelled', 'leaver', 'gone', 'stays']) await boss.api('POST', '/orgs/acme/members', { loginId: id, role: 'member' });
  for (const name of ['api', 'renamed', 'moved', 'doomed']) await boss.api('POST', '/orgs/acme/projects', { name, scope: 'PRIVATE', vcs: 'GIT' });
  const work = mkdtempSync(join(tmpdir(), 'yona-team-data-git-'));
  const git = (...args) => execFileSync('git', ['-c', 'credential.helper=', '-c', 'user.email=s@example.com', '-c', 'user.name=S', ...args], { cwd: work, stdio: 'pipe' });
  git('init', '-q', '-b', 'master'); writeFileSync(join(work, 'README.md'), '# api\n'); git('add', '.'); git('commit', '-qm', 'first'); git('push', '-q', `http://boss:${boss.token}@${server.base.slice(7)}/acme/api`, 'master'); rmSync(work, { recursive: true, force: true });

  const orgId = (name) => `(select id from organization where name = '${name}')`; const userId = (id) => `(select id from n4user where login_id = '${id}')`;
  const teamId = (name) => `(select id from team where name = '${name}')`; const projectId = (name) => `(select id from project where owner = 'acme' and name = '${name}')`;
  const insertTeam = (name, org) => `insert into team(organization_id, name, notifications_enabled, created_date) values (${orgId(org)}, '${name}', true, current_timestamp)`;
  const insertMember = (team, id, role = 'MEMBER') => `insert into team_user(team_id, user_id, "ROLE", created_date) values (${teamId(team)}, ${userId(id)}, '${role}', current_timestamp)`;
  const insertGrant = (team, project, permission) => `insert into team_project(team_id, project_id, permission, created_date) values (${teamId(team)}, ${projectId(project)}, '${permission}', current_timestamp)`;
  server.sql([
    insertTeam('design', 'acme'), insertTeam('core', 'acme'), insertTeam('alone', 'solo'), insertMember('alone', 'boss', 'MAINTAINER'),
    ...['expelled', 'leaver', 'gone', 'stays'].flatMap((id) => [insertMember('design', id), ...(id === 'stays' ? [] : [insertMember('core', id)])]),
    ...['api', 'moved', 'doomed'].flatMap((name) => [insertGrant('design', name, 'WRITE'), insertGrant('core', name, 'READ')]),
  ].join(';'));

  const members = () => server.sql(`select t.name, u.login_id from team_user tu join team t on t.id = tu.team_id join n4user u on u.id = tu.user_id where t.name <> 'alone' order by 1, 2`).map((r) => r.join(':'));
  const grants = (project, owner = 'acme') => server.sql(`select t.name, tp.permission from team_project tp join team t on t.id = tp.team_id join project p on p.id = tp.project_id where p.owner = '${owner}' and p.name = '${project}' order by 1`).map((r) => r.join(':'));
  const teams = () => server.sql('select name from team order by 1').map((r) => r[0]);
  const BOTH = ['core:READ', 'design:WRITE'];

  const pageOf = async (id) => { const s = await new Session(server.base).login(id); const c = await browser.newContext({ viewport: { width: 1280, height: 900 }, locale: 'ko-KR', baseURL: server.base }); await c.addCookies(s.playwrightCookies()); const p = await c.newPage(); p.on('dialog', (d) => d.accept()); return p; };
  const pages = {}; for (const id of ['boss', 'leaver', 'receiver']) pages[id] = await pageOf(id); pages.site = await pageOf(ADMIN.loginId);
  const go = async (page, path) => (await page.goto(path, { waitUntil: 'networkidle' })).status();
  const press = async (page, target) => { await Promise.all([page.waitForLoadState('networkidle'), page.locator(target).first().click()]); await page.waitForTimeout(900); };

  let step = 0;
  /** 장면 하나를 돌리고 [expected]와 견준다. 장면이 오류로 멈춰도 다음 장면을 이어 간다. */
  const scene = async (name, page, expected, act) => {
    let actual; try { actual = await act(); } catch (e) { actual = `오류: ${String(e.message).split('\n')[0]}`; }
    const ok = same(actual, expected); if (!ok) failed++;
    await page.screenshot({ path: join(out, `${String(++step).padStart(2, '0')}.png`) }).catch(() => {});
    console.log(`${ok ? '통과' : '실패'}  ${step}. ${name}${ok ? '' : `\n      기대 ${JSON.stringify(expected)}\n      결과 ${JSON.stringify(actual)}`}`);
  };
  const NOTICE = '같은 이름의 팀이 있어';

  await scene('팀과 같은 이름으로는 프로젝트를 만들지 못하고 팀이 있다고 알린다', pages.boss, { notice: true, made: 0 }, async () => {
    await go(pages.boss, '/projectform'); await pages.boss.locator('select[name=owner]').selectOption('acme', { force: true }); await pages.boss.locator('input[name=name]').fill('Design'); await press(pages.boss, '#newProjectForm button.ybtn-success');
    return { notice: (await pages.boss.locator('body').innerText()).includes(NOTICE), made: server.sql(`select id from project where owner = 'acme' and lower(name) = 'design'`).length };
  });
  await scene('프로젝트의 이름을 팀의 이름으로 바꾸지 못하고 팀이 있다고 알린다', pages.boss, { notice: true, name: 1 }, async () => {
    await go(pages.boss, '/acme/renamed/settingform'); await pages.boss.locator('input[name=name]').fill('core'); await press(pages.boss, 'form:has(input[name=name]) button[type=submit]');
    return { notice: (await pages.boss.locator('body').innerText()).includes(NOTICE), name: server.sql(`select id from project where owner = 'acme' and name = 'renamed'`).length };
  });
  await scene('같은 조직으로 포크하면 팀의 권한이 함께 오고 개인 계정으로 포크하면 오지 않는다', pages.boss, { inside: BOTH, personal: [], forks: 2 }, async () => {
    for (const [owner, name] of [['acme', 'api-inside'], ['boss', 'api-personal']]) {
      await go(pages.boss, `/acme/api/newFork?forkOwner=${owner}`); await pages.boss.locator('input[name=name]:not([type=hidden])').fill(name); await press(pages.boss, 'form[action$="/fork"] button[type=submit]');
      await pages.boss.waitForURL((u) => u.pathname === `/${owner}/${name}`, { timeout: 20000 });
    }
    return { inside: grants('api-inside'), personal: grants('api-personal', 'boss'), forks: server.sql(`select id from project where name in ('api-inside', 'api-personal')`).length };
  });
  await scene('내보낸 구성원이 조직의 모든 팀에서 빠지고 남은 사람은 그대로이다', pages.boss, ['core:gone', 'core:leaver', 'design:gone', 'design:leaver', 'design:stays'], async () => {
    await go(pages.boss, '/organizations/acme/members'); const id = server.sql(`select id from n4user where login_id = 'expelled'`)[0][0];
    await pages.boss.locator(`[data-action=delete][data-href*="/member/${id}/"]`).click(); await press(pages.boss, '#deleteBtn');
    return members();
  });
  await scene('스스로 나간 구성원도 조직의 모든 팀에서 빠진다', pages.leaver, ['core:gone', 'design:gone', 'design:stays'], async () => {
    await go(pages.leaver, '/organizations/acme'); await pages.leaver.locator('#groupLeaveBtn').click(); await press(pages.leaver, '#leaveBtn');
    return members();
  });
  await scene('사이트 관리자가 지운 사용자가 팀에서 빠진다', pages.site, ['design:stays'], async () => {
    await go(pages.site, '/sites/userList'); await pages.site.locator('[data-toggle=account-delete][data-user-id=gone]').click(); await press(pages.site, '#accountToggleBtn');
    return members();
  });
  await scene('프로젝트를 개인에게 이전하면 팀의 권한이 없어지고 다른 프로젝트의 권한은 남는다', pages.receiver, { moved: 1, left: [], api: BOTH }, async () => {
    await go(pages.boss, '/acme/moved/setting/danger'); await pages.boss.locator('#owner').fill('receiver'); await pages.boss.locator('#btnTransfer').click(); await pages.boss.locator('#transferConfirmName').fill('acme/moved'); await press(pages.boss, '#btnTransferExec');
    const [id, key] = server.sql('select id, confirm_key from project_transfer')[0]; await go(pages.receiver, `/project/transfer/${id}/${key}`);
    return { moved: server.sql(`select id from project where owner = 'receiver' and name = 'moved'`).length, left: grants('moved', 'receiver'), api: grants('api') };
  });
  await scene('팀에 권한을 준 프로젝트가 지워지고 팀은 남는다', pages.boss, { left: 0, rows: 0, teams: ['alone', 'core', 'design'] }, async () => {
    const before = server.sql(`select id from project where owner = 'acme' and name = 'doomed'`)[0][0];
    await go(pages.boss, '/acme/doomed/setting/danger'); await pages.boss.locator('#btnDelete').click(); await pages.boss.locator('#deleteConfirmName').fill('acme/doomed'); await press(pages.boss, '#btnDeleteExec');
    return { left: server.sql(`select id from project where id = ${before}`).length, rows: server.sql(`select id from team_project where project_id = ${before}`).length, teams: teams() };
  });
  await scene('팀이 있는 조직이 지워지고 그 조직의 팀만 없어진다', pages.boss, { left: 0, teams: ['core', 'design'] }, async () => {
    await go(pages.boss, '/organizations/solo/deleteForm'); await pages.boss.locator('#btnDelete').click(); await pages.boss.locator('#deleteConfirmName').fill('solo'); await press(pages.boss, '#btnDeleteExec');
    return { left: server.sql(`select id from organization where name = 'solo'`).length, teams: teams() };
  });
  await scene('내보낸 파일을 다시 가져오면 지운 팀과 구성원과 권한이 돌아온다', pages.site, { teams: ['core', 'design'], members: ['design:stays'], api: BOTH }, async () => {
    const file = join(dataDir, 'export.json'); writeFileSync(file, await (await pages.site.context().request.get('/sites/export')).body());
    server.sql('delete from team_project; delete from team_user; delete from team');
    await go(pages.site, '/sites/data'); await pages.site.locator('input[name=data]').setInputFiles(file); await press(pages.site, '#importForm button[type=submit]'); await pages.site.waitForTimeout(4000);
    return { teams: teams(), members: members(), api: grants('api') };
  });
  console.log(`장면 ${step}개 가운데 ${failed}개가 실패했다`);
} finally { await browser.close(); await server.stop(); rmSync(dataDir, { recursive: true, force: true }); }
process.exit(failed ? 1 : 0);

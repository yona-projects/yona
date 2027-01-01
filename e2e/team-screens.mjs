// 팀을 화면으로만 만들고 고치면서 권한이 바로 따라오는지, "참여 중인 프로젝트"가 다섯 곳에서 같은지 확인한다(X-44 T4, yona-v2-wiki/architecture/team-stage-4.md 6.2절).
// 한 장면에 되는 사람과 안 되는 사람을 함께 둔다. 마지막에 팀 화면을 세 가지 폭으로 찍고 가로로 넘치는지 잰다.
//
// 실행: node e2e/team-screens.mjs --jar <jar> [--out 캡처 폴더] [--port 19325]
// 하나라도 어긋나면 종료 코드 1이다.
import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { chromium } from 'playwright';
import { startServer } from './lib/server.mjs';
import { Session } from './lib/http.mjs';

const option = (name, fallback) => { const i = process.argv.indexOf(`--${name}`); return i < 0 ? fallback : process.argv[i + 1]; };
const out = resolve(option('out', 'report/team-screens')); mkdirSync(out, { recursive: true });
const dataDir = mkdtempSync(join(tmpdir(), 'yona-team-screens-'));
const server = await startServer({ port: Number(option('port', 19325)), dataDir, jar: option('jar', null), extraArgs: ['--yona.smtp.mock=true'], sharedDb: true });
const browser = await chromium.launch();
let failed = 0;

try {
  // --- 자료: 조직 하나. boss가 조직 관리자이다
  //   lead: 팀을 만든다 / crew: 팀에 들어간다 / plain: 팀이 없는 조직 구성원 / keeper: secret의 관리자 / stranger: 조직 밖
  const people = ['boss', 'lead', 'crew', 'plain', 'keeper', 'stranger'];
  for (const id of people) await new Session(server.base).signup(id, `Name ${id}`, `${id}@example.com`);
  const sessions = {}; for (const id of people) { sessions[id] = await new Session(server.base).login(id); await sessions[id].deviceToken(); }
  const boss = sessions.boss; await boss.api('POST', '/orgs', { name: 'acme' });
  for (const id of ['lead', 'crew', 'plain']) await boss.api('POST', '/orgs/acme/members', { loginId: id, role: 'member' });
  const git = (cwd, ...args) => execFileSync('git', ['-c', 'credential.helper=', '-c', 'user.email=s@example.com', '-c', 'user.name=S', ...args], { cwd, stdio: 'pipe', env: { ...process.env, GIT_TERMINAL_PROMPT: '0' } });
  const remote = (id, project) => `http://${id}:${sessions[id].token}@${server.base.slice(7)}/acme/${project}`;
  let commits = 0;
  /** [id]가 복제하고 커밋 하나를 올려 본다. `push`, `clone`, `none` 가운데 어디까지 되었는지를 돌려준다. */
  const reach = (id, project) => {
    const dir = mkdtempSync(join(tmpdir(), 'yona-team-screens-git-')); let done = 'none';
    try { git(dir, 'clone', '-q', remote(id, project), 'work'); done = 'clone'; const work = join(dir, 'work'); writeFileSync(join(work, `f${++commits}.txt`), id); git(work, 'add', '.'); git(work, 'commit', '-qm', `commit ${commits}`); git(work, 'push', '-q', 'origin', 'HEAD'); done = 'push'; }
    catch (e) { if (!/\b403\b|forbidden|denied/i.test(String(e.stderr))) throw e; } finally { rmSync(dir, { recursive: true, force: true }); }
    return done;
  };
  const create = async (name, scope, empty = false) => {
    await boss.api('POST', '/orgs/acme/projects', { name, scope, vcs: 'GIT' }); if (empty) return; const dir = mkdtempSync(join(tmpdir(), 'yona-team-screens-seed-'));
    git(dir, 'init', '-q', '-b', 'master'); writeFileSync(join(dir, 'README.md'), `# ${name}\n`); git(dir, 'add', '.'); git(dir, 'commit', '-qm', 'first'); git(dir, 'push', '-q', remote('boss', name), 'master'); rmSync(dir, { recursive: true, force: true });
  };
  await create('secret', 'PRIVATE'); await create('hidden', 'PRIVATE'); await create('vault', 'PUBLIC'); await create('blank', 'PRIVATE', true);
  await boss.api('POST', '/owners/acme/projects/secret/members', { loginId: 'keeper', role: 'manager' });
  await boss.api('POST', '/owners/acme/projects/vault/members', { loginId: 'keeper', role: 'member' });
  await boss.api('POST', '/owners/acme/projects/blank/members', { loginId: 'plain', role: 'member' });
  await boss.api('PATCH', '/owners/acme/projects/vault', { isCodeAccessibleMemberOnly: true });
  await boss.api('POST', '/owners/acme/projects/secret/issues', { issues: [{ title: '첫 이슈', body: '본문' }] });
  await sessions.crew.api('POST', '/user/projects', { name: 'mine', scope: 'PRIVATE', vcs: 'GIT' });

  const pages = {};
  for (const id of people) { const c = await browser.newContext({ viewport: { width: 1280, height: 900 }, locale: 'ko-KR', baseURL: server.base }); await c.addCookies(sessions[id].playwrightCookies()); pages[id] = await c.newPage(); pages[id].setDefaultTimeout(8000); }
  const go = async (id, path) => (await pages[id].goto(path, { waitUntil: 'networkidle' })).status();
  const count = (id, selector) => pages[id].locator(selector).count();
  /** 누르고 다음 화면이 다 뜰 때까지 기다린다. */
  const press = async (id, selector) => { await Promise.all([pages[id].waitForNavigation({ waitUntil: 'networkidle' }), pages[id].locator(selector).first().click()]); };
  /** select2로 꾸민 고르기 상자에서 글자가 [text]인 것을 눌러 고른다. */
  const choose = async (id, select, text) => { await pages[id].locator(`${select} + .select2 .select2-selection`).click(); await pages[id].locator('.select2-results__option', { hasText: text }).first().click(); };
  const at = (id) => decodeURIComponent(new URL(pages[id].url()).pathname);
  const TEAM = '/organizations/acme/teams/디자인';

  let step = 0;
  /** 장면 하나를 돌리고 [expected]와 견준다. [shown]의 화면을 남긴다. 장면이 오류로 멈춰도 다음 장면을 이어 간다. */
  const scene = async (name, shown, expected, act) => {
    let actual; try { actual = await act(); } catch (e) { actual = `오류: ${String(e.message).split('\n')[0]}`; }
    const ok = JSON.stringify(actual) === JSON.stringify(expected); if (!ok) failed++;
    await pages[shown].screenshot({ path: join(out, `${String(++step).padStart(2, '0')}.png`), fullPage: true }).catch(() => {});
    console.log(`${ok ? '통과' : '실패'}  ${step}. ${name}${ok ? '' : `\n      기대 ${JSON.stringify(expected)}\n      결과 ${JSON.stringify(actual)}`}`);
  };

  await scene('조직 구성원이 사이드바의 팀에서 한글 이름의 팀을 만들고 공백이 있는 이름은 거절되며 조직 밖의 사람에게는 팀이 없다', 'lead', { stranger: [0, 403], refused: [true, '디자인 팀'], at: TEAM, members: ['lead'], role: '담당자' }, async () => {
    await go('stranger', '/organizations/acme'); const item = await count('stranger', '.shell-sidebar a[href$="/teams"]'); const stranger = [item, await go('stranger', '/organizations/acme/teams')];
    await go('lead', '/organizations/acme'); await pages.lead.locator('.shell-sidebar a[href$="/teams"]').click(); await pages.lead.locator('#new-team').waitFor(); await press('lead', '#new-team');
    await pages.lead.locator('#team-form [name=name]').fill('디자인 팀'); await press('lead', '#team-form button[type=submit]');
    const refused = [(await pages.lead.locator('#team-form .team-error').innerText()).trim().length > 0, await pages.lead.locator('#team-form [name=name]').inputValue()]; await pages.lead.screenshot({ path: join(out, '01-refused.png') });
    await pages.lead.locator('#team-form [name=name]').fill('디자인'); await pages.lead.locator('#team-form [name=description]').fill('화면을 만드는 사람들'); await press('lead', '#team-form button[type=submit]');
    return { stranger, refused, at: at('lead'), members: await pages.lead.locator('#team-members [data-login]').evaluateAll((all) => all.map((e) => e.dataset.login)), role: (await pages.lead.locator('#team-members [data-login=lead] .team-role').innerText()).trim() };
  });
  await scene('담당자가 고르기 상자로 구성원을 넣어 담당자로 바꾸고 일반 구성원에게는 단추가 없다', 'lead', { roles: { crew: '담당자', lead: '담당자' }, back: '구성원', crew: [0, 0, 1], plain: [0, 0, 0] }, async () => {
    await go('lead', TEAM); await choose('lead', '#team-add-member select', 'Name crew'); await press('lead', '#team-add-member button[type=submit]');
    const role = async (value) => { await pages.lead.locator('#team-members [data-login=crew] .team-role-form select').selectOption(value); await press('lead', '#team-members [data-login=crew] .team-role-form button[type=submit]'); return (await pages.lead.locator('#team-members [data-login=crew] .team-role').innerText()).trim(); };
    const promoted = await role('MAINTAINER'); const roles = { crew: promoted, lead: (await pages.lead.locator('#team-members [data-login=lead] .team-role').innerText()).trim() }; const back = await role('MEMBER');
    const buttons = async (id) => { await go(id, TEAM); return [await count(id, '#team-add-member'), await count(id, '.team-role-form'), await count(id, '.team-leave-form')]; };
    return { roles, back, crew: await buttons('crew'), plain: await buttons('plain') };
  });
  await scene('조직 밖의 프로젝트 관리자가 프로젝트의 팀에서 준 권한이 바로 따라온다', 'keeper', { before: [403, 'none'], write: [200, 'push'], read: [200, 'clone'], members: true, removed: [403, 'none'] }, async () => {
    const now = async () => [await go('crew', '/acme/secret'), reach('crew', 'secret')]; const before = await now();
    await go('keeper', '/acme/secret/settingform'); await pages.keeper.locator('.shell-sidebar a[href$="/setting/teams"]').click(); await pages.keeper.locator('#project-add-team').waitFor();
    await choose('keeper', '#project-add-team select[name=teamId]', '디자인'); await pages.keeper.locator('#project-add-team select[name=permission]').selectOption('WRITE'); await press('keeper', '#project-add-team button[type=submit]'); const write = await now();
    const row = '#project-teams [data-team="디자인"]'; await pages.keeper.locator(`${row} summary`).click(); const members = (await pages.keeper.locator(`${row} .team-access-members`).innerText()).includes('@crew'); await pages.keeper.screenshot({ path: join(out, '03-members.png') });
    await pages.keeper.locator(`${row} .team-permission-form select`).selectOption('READ'); await press('keeper', `${row} .team-permission-form button[type=submit]`); const read = await now();
    await press('keeper', `${row} .team-remove-form button[type=submit]`); return { before, write, read, members, removed: await now() };
  });
  await scene('조직 관리자가 확인 창에서 조직의 모든 프로젝트를 열고 프로젝트의 팀에 출처가 나온다', 'boss', { before: 403, canceled: 403, warned: true, after: [200, 200], source: [1, 0, 0], lead: 0 }, async () => {
    const before = await go('crew', '/acme/hidden'); await go('lead', `${TEAM}/projects`); const lead = await count('lead', '#team-all-projects form'); await go('boss', `${TEAM}/projects`);
    const ask = async () => { await pages.boss.locator('#team-all-projects select[name=permission]').selectOption('READ'); await pages.boss.locator('#team-all-projects [data-bs-toggle=modal]').click(); await pages.boss.locator('#team-all-projects .modal.show').waitFor(); await pages.boss.waitForTimeout(400); };
    await ask(); const warned = (await pages.boss.locator('#team-all-projects .modal').innerText()).includes('비공개'); await pages.boss.screenshot({ path: join(out, '04-confirm.png') });
    await pages.boss.locator('#team-all-projects .modal [data-bs-dismiss=modal]').last().click(); await pages.boss.waitForTimeout(500); const canceled = await go('crew', '/acme/hidden');
    await ask(); await press('boss', '#team-all-projects .modal button[type=submit]'); const after = [await go('crew', '/acme/hidden'), await go('crew', '/acme/secret')];
    await go('boss', '/acme/hidden/setting/teams'); const row = '#project-teams [data-team="디자인"]';
    return { before, canceled, warned, after, source: [await count('boss', `${row} .team-source-all`), await count('boss', `${row} .team-source-direct`), await count('boss', `${row} .team-permission-form`)], lead };
  });
  await scene('팀으로 들어간 프로젝트가 다섯 곳에 똑같이 나오고 사용자 페이지에 소용없는 탈퇴 단추가 없다', 'crew', { sidebar: ['blank', 'hidden', 'secret', 'vault'], list: ['blank', 'hidden', 'secret', 'vault'], profile: ['blank', 'hidden', 'secret', 'vault'], rest: ['blank', 'hidden', 'mine', 'secret', 'vault'], movable: true, leave: 0 }, async () => {
    const names = (texts) => [...new Set(texts.map((t) => t.trim().split('/').pop().trim()))].sort(); const links = async (selector) => names(await pages.crew.locator(selector).evaluateAll((all) => all.map((e) => decodeURIComponent(new URL(e.href).pathname))));
    const rest = names((await sessions.crew.api('GET', '/user/projects')).projects.map((p) => p.name));
    await go('crew', '/acme/secret/issue/1'); await go('crew', '/acme/secret/issueform'); const movable = await pages.crew.locator('select#targetProjectId option').evaluateAll((all) => all.map((e) => e.textContent)); const canMove = ['hidden', 'secret', 'vault', 'blank'].every((p) => movable.join(' ').includes(p));
    await go('crew', '/projects?tab=joined'); const list = await links('.shell-main .header a[href*="/acme/"]');
    const fragment = await (await pages.crew.context().request.get('/user/usermenuTabContentList')).text(); await pages.crew.evaluate((html) => { const box = document.createElement('div'); box.id = 'probe'; box.hidden = true; box.innerHTML = html; document.body.append(box); }, fragment);
    const sidebar = names(await pages.crew.locator('#probe #joinmember [data-location*="/acme/"]').evaluateAll((all) => all.map((e) => e.dataset.location.replace(/\/go$/, '')))); await go('crew', '/crew?selected=projects'); const profile = await links('#joinedProjects a.project-name'); const leave = await count('crew', '#joinedProjects [data-leave-url]');
    return { sidebar, list, profile, rest, movable: canMove, leave };
  });
  await scene('팀의 이름을 바꾸면 새 주소로 가고 조직 관리자가 지우면 구성원이 바로 막힌다', 'boss', { renamed: '/organizations/acme/teams/ux/settings', leadDelete: 0, at: '/organizations/acme/teams', rows: 0, crew: 403 }, async () => {
    await go('lead', `${TEAM}/settings`); await pages.lead.locator('#team-settings [name=name]').fill('ux'); await press('lead', '#team-settings button[type=submit]'); const renamed = at('lead'); const leadDelete = await count('lead', '#team-delete');
    await go('boss', '/organizations/acme/teams/ux/settings'); await pages.boss.locator('#team-delete [data-bs-toggle=modal]').click(); await pages.boss.locator('#team-delete .modal.show').waitFor(); await pages.boss.waitForTimeout(400); await pages.boss.screenshot({ path: join(out, '06-delete.png') }); await press('boss', '#team-delete .modal button[type=submit]');
    return { renamed, leadDelete, at: at('boss'), rows: await count('boss', '#team-list [data-team]'), crew: await go('crew', '/acme/hidden') };
  });
  await scene('조직 설정에서 구성원의 팀 만들기를 끄면 구성원에게 단추와 화면이 없고 조직 관리자는 만든다', 'boss', { before: [1, 200], after: [0, 403], boss: [1, 200] }, async () => {
    const can = async (id) => { await go(id, '/organizations/acme/teams'); return [await count(id, '#new-team'), await go(id, '/organizations/acme/teamform')]; }; const before = await can('plain');
    await go('boss', '/organizations/acme/settingform'); await pages.boss.locator('#team-policy [name=membersCanCreate][value=false]').check(); await press('boss', '#team-policy button[type=submit]');
    const result = { before, after: await can('plain'), boss: await can('boss') }; await go('boss', '/organizations/acme/settingform'); return result;
  });
  await scene('올릴 수 있는 사람에게 처음 올리는 방법이 보이고 코드를 볼 수 없는 사람에게 복제 주소가, 읽기 팀에게 새 마일스톤이 없다', 'plain', { push: { boss: true, plain: true, crew: false }, clone: { keeper: 1, plain: 0 }, milestone: { boss: 1, crew: 0 } }, async () => {
    await go('boss', '/organizations/acme/teamform'); await pages.boss.locator('#team-form [name=name]').fill('readers'); await press('boss', '#team-form button[type=submit]'); await choose('boss', '#team-add-member select', 'Name crew'); await press('boss', '#team-add-member button[type=submit]');
    await go('boss', '/organizations/acme/teams/readers/projects'); await pages.boss.locator('#team-all-projects select[name=permission]').selectOption('READ'); await pages.boss.locator('#team-all-projects [data-bs-toggle=modal]').click(); await pages.boss.locator('#team-all-projects .modal.show').waitFor(); await pages.boss.waitForTimeout(400); await press('boss', '#team-all-projects .modal button[type=submit]');
    const each = async (ids, path, read) => { const result = {}; for (const id of ids) { await go(id, path); result[id] = await read(id); } return result; };
    const clone = await each(['keeper', 'plain'], '/acme/vault', (id) => count(id, '#cloneURL'));
    const milestone = await each(['boss', 'crew'], '/acme/secret/issue/1', (id) => count(id, '.shell-main a[href$="/newMilestoneForm"]'));
    return { push: await each(['boss', 'crew', 'plain'], '/acme/blank/code', async (id) => (await pages[id].locator('body').innerText()).includes('git push')).then(({ boss, plain, crew }) => ({ boss, plain, crew })), clone, milestone };
  });

  await scene('줄바꿈이 있는 설명을 화면의 제한까지 쓸 수 있고 넘게는 쓰지 못한다', 'boss', { created: '/organizations/acme/teams/lines', length: 255 }, async () => {
    const text = ['가', '나', '다', '라'].map((c) => c.repeat(63)).join('\n'); await go('boss', '/organizations/acme/teamform'); await pages.boss.locator('#team-form [name=name]').fill('lines');
    await pages.boss.locator('#team-form [name=description]').click(); await pages.boss.keyboard.insertText(text + '넘침'); await press('boss', '#team-form button[type=submit]'); const created = at('boss');
    await go('boss', `${created}/settings`); return { created, length: (await pages.boss.locator('#team-settings [name=description]').inputValue()).length };
  });

  await scene('팀 설정의 저장이 거절되면 쓴 이름과 끈 멘션 알림이 그대로 있다', 'boss', { status: 'taken', checked: false, saved: true }, async () => {
    const lines = '/organizations/acme/teams/lines/settings'; await go('boss', '/organizations/acme/teamform'); await pages.boss.locator('#team-form [name=name]').fill('taken'); await press('boss', '#team-form button[type=submit]');
    await go('boss', lines); const saved = await pages.boss.locator('#team-notifications').isChecked(); await pages.boss.locator('#team-notifications').uncheck(); await pages.boss.locator('#team-settings [name=name]').fill('taken'); await press('boss', '#team-settings button[type=submit]');
    return { status: await pages.boss.locator('#team-settings [name=name]').inputValue(), checked: await pages.boss.locator('#team-notifications').isChecked(), saved };
  });

  await scene('넣을 사람이 없으면 구성원을 넣는 폼이 없고, 신청한 뒤 팀으로 들어온 사람은 신청을 취소한다', 'crew', { form: [1, 0], request: 1, afterTeam: [1, 0], canceled: 0 }, async () => {
    const T = '/organizations/acme/teams/everyone'; await go('boss', '/organizations/acme/teamform'); await pages.boss.locator('#team-form [name=name]').fill('everyone'); await press('boss', '#team-form button[type=submit]'); const form = [await count('boss', '#team-add-member')];
    server.sql(`insert into team_user(team_id, user_id, "ROLE", created_date) select t.id, ou.user_id, 'MEMBER', current_timestamp from organization_user ou join team t on t.organization_id = ou.organization_id where t.name = 'everyone' and not exists (select 1 from team_user tu where tu.team_id = t.id and tu.user_id = ou.user_id)`); await go('boss', T); form.push(await count('boss', '#team-add-member'));
    await boss.api('POST', '/orgs/acme/projects', { name: 'joinme', scope: 'PUBLIC', vcs: 'GIT' }); await go('crew', '/acme/joinme'); const enroll = (path) => count('crew', `.enrollBtn[href$="${path}"]`); const request = await enroll('/joinme/enroll');
    await pages.crew.locator('.project-util .dropdown-toggle').first().click(); await pages.crew.locator('.enrollBtn[href$="/joinme/enroll"]').click(); await pages.crew.waitForTimeout(1500); await boss.api('PUT', '/orgs/acme/teams/everyone/projects/joinme', { permission: 'write' });
    await go('crew', '/acme/joinme'); const afterTeam = [await enroll('/cancel/enroll'), await enroll('/joinme/enroll')]; await pages.crew.locator('.project-util .dropdown-toggle').first().click(); await pages.crew.locator('.enrollBtn[href$="/cancel/enroll"]').click(); await pages.crew.waitForTimeout(1500); await go('crew', '/acme/joinme'); return { form, request, afterTeam, canceled: await enroll('/cancel/enroll') };
  });

  // --- 폭마다 찍는다. 팀이 있는 화면을 보이도록 자료를 조금 더 넣는다
  if (!failed) {
    await go('boss', '/organizations/acme/teams/readers'); await choose('boss', '#team-add-member select', 'Name lead'); await press('boss', '#team-add-member button[type=submit]');
    await go('boss', '/organizations/acme/teams/readers/projects'); await choose('boss', '#team-add-project select[name=projectId]', 'secret'); await pages.boss.locator('#team-add-project select[name=permission]').selectOption('WRITE'); await press('boss', '#team-add-project button[type=submit]');
    const T = '/organizations/acme/teams'; const shots = { list: T, form: '/organizations/acme/teamform', members: `${T}/readers`, projects: `${T}/readers/projects`, settings: `${T}/readers/settings`, access: '/acme/secret/setting/teams', policy: '/organizations/acme/settingform' }; let wide = [];
    for (const width of [1280, 820, 390]) { await pages.boss.setViewportSize({ width, height: 900 }); for (const [name, path] of Object.entries(shots)) { await go('boss', path); const over = await pages.boss.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth); if (over > 0) wide.push(`${name}@${width}+${over}`); await pages.boss.screenshot({ path: join(out, `w${width}-${name}.png`), fullPage: true }); } }
    if (wide.length) failed++; console.log(wide.length ? `실패  가로로 넘친다: ${wide.join(', ')}` : '통과  세 가지 폭에서 가로로 넘치지 않는다');
  }
  await scene('읽을 수 없는 프로젝트의 번호로 팀에 권한을 주려 하면 없는 번호와 같은 답이다', 'boss', { hidden: 404, none: 404 }, async () => {
    const id = Number(server.sql("select id from project where name = 'secret'")[0][0]); await go('plain', '/organizations/acme/teams'); const team = await pages.plain.locator('#team-list [data-team]').first().getAttribute('data-team');
    const post = (project) => pages.plain.evaluate(async ([team, project]) => { const token = document.cookie.split('; ').find((c) => c.startsWith('XSRF-TOKEN='))?.slice(11); return (await fetch(`/organizations/acme/teams/${encodeURIComponent(team)}/projects`, { method: 'POST', headers: { 'Content-Type': 'application/x-www-form-urlencoded', ...(token ? { 'X-XSRF-TOKEN': token } : {}) }, body: `projectId=${project}&permission=READ` })).status; }, [team, project]);
    return { hidden: await post(id), none: await post(99999999) };
  });
  await scene('쓰이는 라벨을 지우려 하면 확인 창에 쓰이는 수가 나오고, 쓰이지 않는 라벨은 나오지 않는다', 'boss', { free: false, used: true, rows: 0 }, async () => {
    await boss.api('POST', '/owners/acme/projects/secret/labels', { labels: [{ labelName: '쓰임', labelColor: '#ff0000', category: '확인' }, { labelName: '안쓰임', labelColor: '#00ff00', category: '확인' }] });
    server.sql("insert into issue_issue_label(issue_id, issue_label_id) select i.id, l.id from issue i, issue_label l where i.project_id = l.project_id and i.number = 1 and l.name = '쓰임'");
    await go('boss', '/acme/secret/issue/labelsform'); const row = (name) => pages.boss.locator('#labelsList tr', { has: pages.boss.locator(`.issue-label[data-label-name="${name}"]`) }); const dialog = pages.boss.locator('#yobiDialog.show');
    const ask = async (name) => { await row(name).locator('[data-delete-uri]').click(); await dialog.waitFor(); await pages.boss.waitForTimeout(500); return (await dialog.innerText()).includes('이슈 1건, 게시글 0건, 풀 리퀘스트 0건'); };
    const free = await ask('안쓰임'); await dialog.locator('.buttons button').first().click(); await dialog.waitFor({ state: 'detached' }); await pages.boss.waitForTimeout(400);
    const used = await ask('쓰임'); await pages.boss.screenshot({ path: join(out, 'label-delete.png') }); await dialog.locator('.buttons button').last().click(); await pages.boss.waitForTimeout(1200);
    return { free, used, rows: await row('쓰임').count() };
  });
  await scene('코드를 볼 수 없는 사람은 풀 리퀘스트의 담당자로 고를 수 없다', 'keeper', { list: { keeper: true, plain: false }, search: { keeper: true, plain: false } }, async () => {
    await go('keeper', '/acme/vault/newPullRequestForm'); const search = {}; const options = () => pages.keeper.locator('.select2-results').innerText();
    await pages.keeper.locator('#assignee + .select2 .select2-selection').click(); await pages.keeper.waitForTimeout(1500); const all = await options();
    for (const who of ['keeper', 'plain']) { await pages.keeper.locator('.select2-search__field').last().fill(who); await pages.keeper.waitForTimeout(1500); search[who] = (await options()).includes(`Name ${who}`); }
    return { list: { keeper: all.includes('Name keeper'), plain: all.includes('Name plain') }, search };
  });
  await scene('등록되지 않은 사이트 관리자는 보내는 프로젝트를 고를 수 있고 탈퇴 단추가 없다', 'boss', { from: ['vault'], leave: { boss: 0, keeper: 1 } }, async () => {
    server.sql("insert into site_admin(admin_id) select id from n4user where login_id = 'boss'"); server.sql("delete from project_user where project_id = (select id from project where name = 'vault') and user_id = (select id from n4user where login_id = 'boss')");
    await go('boss', '/acme/vault/newPullRequestForm'); const from = (await pages.boss.locator('#fromProjectId option').allInnerTexts()).filter(Boolean).map((text) => text.split('/').pop().trim());
    const leave = {}; for (const id of ['boss', 'keeper']) { await go(id, '/acme/vault'); leave[id] = await count(id, '#projectLeaveBtn'); } return { from, leave };
  });
  await scene('대소문자를 다르게 부른 사람도 링크가 되고, 담당자 필터에는 풀 리퀘스트를 볼 수 있는 사람만 있다', 'keeper', { link: '/crew', filter: { keeper: true, plain: false } }, async () => {
    const made = await boss.api('POST', '/owners/acme/projects/vault/issues', { issues: [{ title: '대소문자', body: '@Crew 확인' }] }); await go('keeper', new URL(made[0].location, server.base).pathname);
    const link = await pages.keeper.locator('a.user-link', { hasText: 'Name crew' }).first().getAttribute('href').catch(() => null);
    await go('keeper', '/acme/vault/pullRequests'); const names = await pages.keeper.locator('select[name=assigneeId] option').allInnerTexts(); return { link, filter: { keeper: names.some((n) => n.includes('Name keeper')), plain: names.some((n) => n.includes('Name plain')) } };
  });
  await scene('읽기 팀의 사람도 내게 할당된 이슈를 고르고, 비공개 프로젝트의 담당자를 찾으면 열 수 있는 사람만 나온다', 'crew', { mine: 1, found: { keeper: true, plain: false } }, async () => {
    await go('crew', '/acme/secret/issues'); const mine = await pages.crew.locator('select#assigneeId option:not([data-login-id])', { hasText: '할당된 이슈' }).count();
    const found = {}; for (const who of ['keeper', 'plain']) found[who] = (await (await pages.boss.context().request.get(`/acme/secret/assignableUsers?query=${who}`, { headers: { Accept: 'application/json' } })).text()).includes(`"${who}"`); return { mine, found };
  });
  await scene('긴 조직/팀 이름을 끝까지 쳐도 멘션 후보가 나오고, 그룹 공개 프로젝트의 팀 화면은 이미 가진 권한이 줄지 않는다고 알린다', 'boss', { shown: true, notice: { vault: 1, secret: 0 } }, async () => {
    await boss.api('POST', '/orgs/acme/teams', { name: 'platform-engineering' }); await go('boss', '/acme/secret/issue/1'); const box = pages.boss.locator('textarea[name=contents]').first(); await box.click(); await pages.boss.keyboard.type('@acme/platform-engineer', { delay: 40 });
    const shown = await pages.boss.getByText('acme/platform-engineering').first().waitFor({ timeout: 4000 }).then(() => true, () => false); await pages.boss.screenshot({ path: join(out, 'mention-long.png') });
    const notice = {}; for (const name of ['vault', 'secret']) { await go('boss', `/acme/${name}/setting/teams`); notice[name] = await count('boss', '#team-scope-notice'); if (name === 'vault') await pages.boss.screenshot({ path: join(out, 'team-scope-notice.png') }); } return { shown, notice };
  });
  await scene('읽기 팀으로만 코드를 보는 조직 관리자에게는 브랜치를 지우거나 기본으로 정하는 단추가 없다', 'lead', { lead: [200, 0], keeper: [200, 1] }, async () => {
    await boss.api('PATCH', '/orgs/acme/members/lead', { role: 'admin' }); await boss.api('POST', '/orgs/acme/teams', { name: 'viewers' }); await boss.api('PUT', '/orgs/acme/teams/viewers/members/lead', { role: 'member' }); await boss.api('PUT', '/orgs/acme/teams/viewers/projects/vault', { permission: 'read' });
    await boss.api('PATCH', '/owners/acme/projects/vault/members/keeper', { role: 'manager' }); const dir = mkdtempSync(join(tmpdir(), 'yona-team-screens-branch-')); git(dir, 'clone', '-q', remote('keeper', 'vault'), '.'); git(dir, 'push', '-q', 'origin', 'HEAD:refs/heads/old'); rmSync(dir, { recursive: true, force: true });
    const seen = {}; for (const id of ['lead', 'keeper']) { const status = await go(id, '/acme/vault/branches'); seen[id] = [status, Math.min(1, await count(id, '[data-request-method=delete], [data-request-uri$="/setAsDefault"]'))]; } return seen;
  });
  const rest = async (who, method, path, body) => (await fetch(`${server.base}/-_-api/v1${path}`, { method, headers: { Authorization: `token ${who.token}`, 'Content-Type': 'application/json' }, body: JSON.stringify(body) })).status;
  await scene('읽기 팀으로만 코드를 보는 조직 관리자는 설정과 REST에서도 기본 브랜치를 바꾸지 못한다', 'lead', { lead: [200, 0, 403], keeper: [200, 1, 200] }, async () => {
    const seen = {}; for (const [id, who] of [['lead', sessions.lead], ['keeper', sessions.keeper]]) { const status = await go(id, '/acme/vault/settingform'); seen[id] = [status, await count(id, '#project-default-branch'), await rest(who, 'PATCH', '/owners/acme/projects/vault', { defaultBranch: 'old' })]; } return seen;
  });
  await scene('비공개 프로젝트에서는 읽을 수 없는 조직 구성원이 멘션의 후보가 아니고, 팀 설명의 줄바꿈이 보인다', 'keeper', { offered: [false, true], lines: [true, true] }, async () => {
    const offered = await pages.keeper.evaluate(async () => { const json = await (await fetch('/acme/secret/mentionList?mentionType=user', { headers: { Accept: 'application/json' } })).text(); return ['plain', 'boss'].map((id) => json.includes(`"${id}"`)); });
    await boss.api('PATCH', '/orgs/acme/teams/viewers', { description: '첫 줄\n둘째 줄' }); const lines = [];
    for (const [path, selector] of [['/organizations/acme/teams/viewers', '.team-title-desc'], ['/organizations/acme/teams', '[data-team="viewers"] .team-row-desc, .team-row-desc']]) { await go('boss', path); lines.push((await pages.boss.locator(selector, { hasText: '첫 줄' }).first().innerText()).includes('\n')); } await pages.boss.screenshot({ path: join(out, 'team-description.png') });
    return { offered, lines };
  });
  await scene('모든 프로젝트에 쓰기인 다른 팀에도 들어 있는 사람이 읽기 팀으로 코드를 보면 올리지 못하고, 풀 리퀘스트에서는 볼 수 있는 사람만 찾아 부른다', 'keeper', { alone: 'none', both: 'clone', member: 'push', offered: [false, true, true] }, async () => {
    const team = async (name, body) => { await boss.api('POST', '/orgs/acme/teams', { name }); if (body) await boss.api('PATCH', `/orgs/acme/teams/${name}`, body); await boss.api('PUT', `/orgs/acme/teams/${name}/members/plain`, { role: 'member' }); };
    await team('everywhere', { allProjectsPermission: 'write' }); const alone = await reach('plain', 'vault'); await team('lookers'); await boss.api('PUT', '/orgs/acme/teams/lookers/projects/vault', { permission: 'read' }); const both = await reach('plain', 'vault');
    const dir = mkdtempSync(join(tmpdir(), 'yona-team-screens-topic-')); git(dir, 'clone', '-q', remote('keeper', 'vault'), '.'); writeFileSync(join(dir, 'topic.txt'), 't'); git(dir, 'add', '.'); git(dir, 'commit', '-qm', 'topic'); git(dir, 'push', '-q', 'origin', 'HEAD:refs/heads/topic'); rmSync(dir, { recursive: true, force: true });
    const made = await sessions.keeper.api('POST', '/owners/acme/projects/vault/pullrequests', { title: '부르기', body: '본문', fromBranch: 'topic', toBranch: 'master' }); await go('keeper', `/acme/vault/pullRequest/${made.number}`);
    const offered = await pages.keeper.evaluate(async (id) => { const seen = []; for (const who of ['stranger', 'plain', 'lead']) seen.push((await (await fetch(`/acme/vault/mentionListAtPullRequest?pullRequestId=${id}&mentionType=user&query=${who}`, { headers: { Accept: 'application/json' } })).text()).includes(`"${who}"`)); return seen; }, made.id);
    return { alone, both, member: await reach('keeper', 'vault'), offered };
  });
  await scene('보낸 사람은 REST로도 자기 포크의 브랜치를 지우고, 볼 사람이 없는 팀은 멘션에 나오지 않는다', 'boss', { removed: 200, restored: 200, offered: [true, false] }, async () => {
    await create('open', 'PUBLIC'); const { stranger } = sessions; const fork = (await stranger.api('POST', '/owners/acme/projects/open/forks', { owner: 'stranger', name: 'openfork' }));
    const dir = mkdtempSync(join(tmpdir(), 'yona-team-screens-fork-')); git(dir, 'clone', '-q', `http://stranger:${stranger.token}@${server.base.slice(7)}/stranger/openfork`, '.'); writeFileSync(join(dir, 'topic.txt'), 't'); git(dir, 'add', '.'); git(dir, 'commit', '-qm', 'topic'); git(dir, 'push', '-q', 'origin', 'HEAD:refs/heads/topic'); rmSync(dir, { recursive: true, force: true });
    const made = await stranger.api('POST', '/owners/acme/projects/open/pullrequests', { title: '포크의 요청', body: '', fromProject: { owner: 'stranger', name: 'openfork' }, fromBranch: 'topic', toBranch: 'master' }); const at = `/owners/acme/projects/open/pullrequests/${made.number}`;
    for (let i = 0; ; i++) { try { await boss.api('POST', `${at}/merge`, {}); break; } catch (e) { if (i > 20) throw e; await pages.boss.waitForTimeout(500); } }
    const removed = await rest(stranger, 'DELETE', `${at}/fromBranch`); const restored = await rest(stranger, 'POST', `${at}/fromBranch/restore`);
    await boss.api('POST', '/orgs/acme/members', { loginId: 'stranger', role: 'member' }); await boss.api('POST', '/orgs/acme/teams', { name: 'blind' }); await boss.api('PUT', '/orgs/acme/teams/blind/members/stranger', { role: 'maintainer' }); await rest(boss, 'DELETE', '/orgs/acme/teams/blind/members/boss');
    await go('boss', '/acme/secret'); const offered = await pages.boss.evaluate(async () => { const text = await (await fetch('/acme/secret/mentionList?mentionType=user', { headers: { Accept: 'application/json' } })).text(); return ['everywhere', 'blind'].map((name) => text.includes(`"acme/${name}"`)); });
    return { removed, restored, offered };
  });
  await scene('풀 리퀘스트를 쓰는 화면은 코드를 볼 수 있는 팀만, 공유한 이슈를 고치는 화면은 공유받은 사람도 부르게 한다', 'boss', { reading: true, blind: false, shared: true }, async () => {
    const typed = async (id, path, text, wanted) => { await go(id, path); await pages[id].locator('textarea[name=body]').first().click(); await pages[id].keyboard.press('Control+End'); await pages[id].keyboard.type(` ${text}`, { delay: 40 }); return pages[id].locator('.mention-menu').getByText(wanted).first().waitFor({ timeout: 4000 }).then(() => true, () => false); };
    const form = '/acme/vault/newPullRequestForm'; const reading = await typed('boss', form, '@acme/looker', 'acme/lookers'); const blind = await typed('boss', form, '@acme/blin', 'acme/blind'); await pages.boss.screenshot({ path: join(out, 'mention-form.png') });
    const guest = new Session(server.base); await guest.signup('shared', 'Name shared', 'shared@example.com'); await rest(boss, 'POST', '/owners/acme/projects/secret/issues/1/sharers', { sharers: ['shared'] });
    return { reading, blind, shared: await typed('boss', '/acme/secret/issue/1/editform', '@share', 'shared') };
  });
  await scene('읽기만 하는 남의 저장소의 브랜치를 자기 포크로 보내지 못하고, 밖의 사람은 풀 리퀘스트의 후보를 받지 못한다', 'boss', { sent: 403, alive: true, candidates: [403, 403] }, async () => {
    const thief = new Session(server.base); await thief.signup('thief', 'Name thief', 'thief@example.com'); await thief.login('thief'); await thief.deviceToken(); await thief.api('POST', '/owners/acme/projects/open/forks', { owner: 'thief', name: 'grab' });
    const dir = mkdtempSync(join(tmpdir(), 'yona-team-screens-grab-')); git(dir, 'clone', '-q', remote('boss', 'open'), '.'); writeFileSync(join(dir, 'release.txt'), 'r'); git(dir, 'add', '.'); git(dir, 'commit', '-qm', 'release'); git(dir, 'push', '-q', 'origin', 'HEAD:refs/heads/release');
    const own = await browser.newContext({ baseURL: server.base }); await own.addCookies(thief.playwrightCookies()); const page = await own.newPage(); await page.goto('/thief/grab', { waitUntil: 'networkidle' }); const id = async (path) => (await thief.api('GET', `/owners/${path}`)).id;
    // REST는 구성원이 아닌 저장소에서 보내지 못하게 하지만 화면의 요청은 받으므로 화면으로 보낸다
    const sent = await page.evaluate((async ({ path, form }) => { const token = decodeURIComponent((document.cookie.match(/XSRF-TOKEN=([^;]+)/) ?? [])[1] ?? ''); return (await fetch(path, { method: 'POST', headers: { 'X-XSRF-TOKEN': token }, body: new URLSearchParams(form) })).status; }), { path: '/thief/grab/pullRequests', form: { fromProjectId: await id('acme/projects/open'), toProjectId: await id('thief/projects/grab'), fromBranch: 'refs/heads/release', toBranch: 'refs/heads/master', title: '가져오기', body: '' } });
    const alive = String(git(dir, 'ls-remote', 'origin', 'refs/heads/release')).includes('release'); await own.close(); rmSync(dir, { recursive: true, force: true });
    const cookie = [...thief.cookies].map(([k, v]) => `${k}=${v}`).join('; '); const candidates = []; for (const path of ['assignableUsers?target=pullRequest', 'mentionList?mentionType=user&code=true']) candidates.push((await fetch(`${server.base}/acme/vault/${path}`, { headers: { Accept: 'application/json', Cookie: cookie }, redirect: 'manual' })).status);
    return { sent, alive, candidates };
  });
  await scene('받는 쪽의 관리자는 남의 포크가 보내는 브랜치를 바꾸지 못하고, 다른 팀의 관리 권한으로 닫힌 저장소의 태그를 지우지 못한다', 'boss', { branch: 403, title: 200, tag: 403, own: 204 }, async () => {
    const { stranger, keeper, crew } = sessions; const dir = mkdtempSync(join(tmpdir(), 'yona-team-screens-swap-')); git(dir, 'clone', '-q', `http://stranger:${stranger.token}@${server.base.slice(7)}/stranger/openfork`, '.'); writeFileSync(join(dir, 'swap.txt'), 's'); git(dir, 'add', '.'); git(dir, 'commit', '-qm', 'swap'); git(dir, 'push', '-q', 'origin', 'HEAD:refs/heads/swap', 'HEAD:refs/heads/keep'); rmSync(dir, { recursive: true, force: true });
    const made = await stranger.api('POST', '/owners/acme/projects/open/pullrequests', { title: '바꾸기', body: '', fromProject: { owner: 'stranger', name: 'openfork' }, fromBranch: 'swap', toBranch: 'master' }); const at = `/owners/acme/projects/open/pullrequests/${made.number}`;
    const branch = await rest(sessions.lead, 'PATCH', at, { fromBranch: 'keep' }); const title = await rest(sessions.lead, 'PATCH', at, { title: '고친 제목' });
    const tags = mkdtempSync(join(tmpdir(), 'yona-team-screens-tag-')); git(tags, 'clone', '-q', remote('keeper', 'vault'), '.'); git(tags, 'tag', 'v1'); git(tags, 'tag', 'v2'); git(tags, 'push', '-q', 'origin', 'v1', 'v2'); rmSync(tags, { recursive: true, force: true });
    for (const [name, grant] of [['governors', null], ['builders', 'write']]) { await boss.api('POST', '/orgs/acme/teams', { name }); await boss.api('PUT', `/orgs/acme/teams/${name}/members/crew`, { role: 'member' }); if (grant) await boss.api('PUT', `/orgs/acme/teams/${name}/projects/vault`, { permission: grant }); else await boss.api('PATCH', `/orgs/acme/teams/${name}`, { allProjectsPermission: 'admin' }); }
    return { branch, title, tag: await rest(crew, 'DELETE', '/owners/acme/projects/vault/tags/v1'), own: await rest(keeper, 'DELETE', '/owners/acme/projects/vault/tags/v2') };
  });
  await scene('잠긴 지금의 담당자도 담당자 상자에 이름으로 보이고 새로 찾으면 나오지 않는다', 'boss', { shown: true, edit: true, search: false }, async () => {
    await boss.api('POST', '/owners/acme/projects/secret/issues/1/assignees', { assignees: ['crew'] }); server.sql("update n4user set state = 'LOCKED' where login_id = 'crew'");
    const box = async (path) => { await go('boss', path); await pages.boss.waitForTimeout(800); return (await pages.boss.locator('#assignee + .select2').innerText()).includes('Name crew'); };
    const shown = await box('/acme/secret/issue/1'); const edit = await box('/acme/secret/issue/1/editform'); const search = await pages.boss.evaluate(async () => (await (await fetch('/acme/secret/assignableUsers?query=crew', { headers: { Accept: 'application/json' } })).text()).includes('"crew"'));
    return { shown, edit, search };
  });
  await scene('잠긴 계정은 REST로도 팀에 넣지 못하고, 조직 밖의 프로젝트 관리자가 공유하면 쓰기 팀의 사람도 공유받는다', 'keeper', { locked: 409, shared: [true, true] }, async () => {
    const locked = await rest(boss, 'PUT', '/orgs/acme/teams/lookers/members/crew', { role: 'member' }); const id = (await boss.api('GET', '/owners/acme/projects/secret')).id;
    await sessions.keeper.api('POST', '/owners/acme/projects/secret/issues', { issues: [{ title: '공유할 이슈', body: '본문' }] }); const { items } = await sessions.keeper.api('GET', '/owners/acme/projects/secret/issues?state=open'); const issue = items.find((one) => one.title === '공유할 이슈');
    const text = JSON.stringify(await sessions.keeper.api('POST', `/owners/acme/projects/secret/issues/${issue.number}/sharers`, { projects: [id] })); await go('keeper', `/acme/secret/issue/${issue.number}`);
    return { locked, shared: ['keeper', 'plain'].map((who) => text.includes(`"${who}"`)) };
  });
  await scene('읽기 팀으로만 코드를 보는 사람은 다른 팀의 권한으로 풀 리퀘스트를 만들지 못하고 단추도 없다', 'plain', { button: 0, form: 403, rest: 403, keeper: [1, 200] }, async () => {
    const list = '/acme/vault/pullRequests'; const button = async (id) => { await go(id, list); return count(id, 'a[href$="/newPullRequestForm"]'); };
    return { button: await button('plain'), form: await go('plain', '/acme/vault/newPullRequestForm'), rest: await rest(sessions.plain, 'POST', '/owners/acme/projects/vault/pullrequests', { title: 't', body: '', fromBranch: 'keep', toBranch: 'master' }), keeper: [await button('keeper'), await go('keeper', '/acme/vault/newPullRequestForm')] };
  });
  await scene('조직 밖의 프로젝트 관리자가 REST로 팀을 넣으면 설정 화면에 나오고 거두면 사라진다', 'keeper', { put: 200, shown: 1, removed: 204, gone: 0, other: 403 }, async () => {
    const at = (name) => `/orgs/acme/teams/blind/projects/${name}`; const { keeper } = sessions; const row = async () => { await go('keeper', '/acme/secret/setting/teams'); return count('keeper', '#project-teams [data-team="blind"]'); };
    return { put: await rest(keeper, 'PUT', at('secret'), { permission: 'read' }), shown: await row(), removed: await rest(keeper, 'DELETE', at('secret')), gone: await row(), other: await rest(keeper, 'PUT', at('hidden'), { permission: 'read' }) };
  });
  await scene('남의 포크에서 온 풀 리퀘스트와 보내는 브랜치까지 지운 병합된 풀 리퀘스트의 제목을 수정 화면에서 고쳐 저장한다', 'lead', { open: ['고친 열린 요청', true], merged: ['고친 병합된 요청', true] }, async () => {
    const list = (await sessions.lead.api('GET', '/owners/acme/projects/open/pullrequests?state=all')).items; const found = { open: list.find((one) => one.state === 'open'), merged: list.find((one) => one.state === 'merged') }; await rest(sessions.stranger, 'DELETE', `/owners/acme/projects/open/pullrequests/${found.merged.number}/fromBranch`); const seen = {};
    for (const [state, title] of [['open', '고친 열린 요청'], ['merged', '고친 병합된 요청']]) {
      const at = `/acme/open/pullRequest/${found[state].number}`; await go('lead', `${at}/editform`); await pages.lead.waitForTimeout(800); await pages.lead.locator('#title').fill(title); await pages.lead.screenshot({ path: join(out, `pull-edit-${state}.png`) });
      await pages.lead.locator('form.nm button[type=submit]').first().click(); await pages.lead.waitForTimeout(1500); seen[state] = [(await sessions.lead.api('GET', `/owners/acme/projects/open/pullrequests/${found[state].number}`)).title, at === new URL(pages.lead.url()).pathname];
    }
    return seen;
  });
  await scene('원본의 구성원이 아닌 사람도 자기 포크에 푸시한 브랜치의 안내를 원본의 목록에서 본다', 'outsider', { mine: 1, others: 0 }, async () => {
    await create('pushy', 'PUBLIC'); await new Session(server.base).signup('outsider', 'Name outsider', 'outsider@example.com'); const outsider = await new Session(server.base).login('outsider'); await outsider.deviceToken();
    const c = await browser.newContext({ viewport: { width: 1280, height: 900 }, locale: 'ko-KR', baseURL: server.base }); await c.addCookies(outsider.playwrightCookies()); pages.outsider = await c.newPage();
    await outsider.api('POST', '/owners/acme/projects/pushy/forks', { owner: 'outsider', name: 'pushyfork' });
    const dir = mkdtempSync(join(tmpdir(), 'yona-team-screens-banner-')); git(dir, 'clone', '-q', `http://outsider:${outsider.token}@${server.base.slice(7)}/outsider/pushyfork`, '.'); git(dir, 'checkout', '-qb', 'just-pushed'); writeFileSync(join(dir, 'banner.txt'), 'b'); git(dir, 'add', '.'); git(dir, 'commit', '-qm', 'banner'); git(dir, 'push', '-q', 'origin', 'just-pushed'); rmSync(dir, { recursive: true, force: true });
    const link = 'a[href*="pushyfork/newPullRequestForm?fromBranch="][href*="just-pushed"]'; await go('boss', '/acme/pushy/pullRequests'); const others = await count('boss', link); await go('outsider', '/acme/pushy/pullRequests'); return { mine: await count('outsider', link), others };
  });
  await scene('비공개 포크에서 온 풀 리퀘스트의 수정 화면에서 커밋을 눌러 연다', 'lead', { links: true, opened: 200 }, async () => {
    const { stranger, lead } = sessions; const found = (await lead.api('GET', '/owners/acme/projects/open/pullrequests?state=open')).items[0]; await stranger.api('PATCH', '/owners/stranger/projects/openfork', { scope: 'PRIVATE' });
    await go('lead', `/acme/open/pullRequest/${found.number}/editform`); const link = pages.lead.locator('#mergeResult .commit-id a').first(); await link.waitFor({ state: 'attached', timeout: 15000 }); const href = await link.getAttribute('href');
    return { links: Boolean(href), opened: await go('lead', href) };
  });
  await scene('비공개가 된 포크에 보내는 브랜치가 없는 열린 풀 리퀘스트의 수정 화면이 오류를 보이지 않는다', 'lead', { state: 'open', error: 0, notice: 1 }, async () => {
    const { stranger, lead } = sessions; const found = (await lead.api('GET', '/owners/acme/projects/open/pullrequests?state=open')).items[0]; await stranger.api('PATCH', '/owners/stranger/projects/openfork', { scope: 'PRIVATE' });
    server.sql(`update pull_request set from_branch = 'refs/heads/gone' where id = ${found.id}`); // 푸시로 지우면 풀 리퀘스트도 지워지므로 이미 없는 브랜치로 바꾼다
    await go('lead', `/acme/open/pullRequest/${found.number}/editform`); await pages.lead.waitForTimeout(1000);
    return { state: found.state, error: await count('lead', '#status.alert-danger'), notice: await count('lead', '#status.alert-info') };
  });
  console.log(`장면 ${step}개 가운데 ${failed}개가 실패했다`);
} finally { await browser.close(); await server.stop(); rmSync(dataDir, { recursive: true, force: true }); }
process.exit(failed ? 1 : 0);

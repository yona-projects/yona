// 팀의 쓰기와 관리 권한이 프로젝트를 여는지, 코드를 구성원에게만 연 프로젝트에서 화면과 git이 같은 답을 내는지 확인한다(X-44 T2, yona-v2-wiki/architecture/team-stage-2.md 5.3절).
// 화면을 거치지 않고 정해진 상태에서 시작하려고 팀은 DB에 직접 넣는다. 한 장면에 되는 사람과 안 되는 사람을 함께 둔다.
//
// 실행: node e2e/team-access.mjs --jar <jar> [--out 캡처 폴더] [--port 19321]
// 하나라도 어긋나면 종료 코드 1이다.
import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { chromium } from 'playwright';
import { startServer } from './lib/server.mjs';
import { Session } from './lib/http.mjs';

const option = (name, fallback) => { const i = process.argv.indexOf(`--${name}`); return i < 0 ? fallback : process.argv[i + 1]; };
const out = resolve(option('out', 'report/team-access')); mkdirSync(out, { recursive: true });
const dataDir = mkdtempSync(join(tmpdir(), 'yona-team-access-'));
const server = await startServer({ port: Number(option('port', 19321)), dataDir, jar: option('jar', null), extraArgs: ['--yona.smtp.mock=true'], sharedDb: true });
const browser = await chromium.launch();
let failed = 0;

try {
  // --- 자료: 조직 하나, 프로젝트 셋. boss가 모두 만들었다
  //   writer: api와 closed에 쓰기 / lead: api에 관리 / roam: 조직의 모든 프로젝트에 쓰기 / reader: closed에 읽기
  //   plain: 팀이 없는 조직 구성원 / chief: 팀이 없는 조직 관리자 / member: closed의 프로젝트 구성원
  const people = ['boss', 'writer', 'lead', 'roam', 'reader', 'plain', 'chief', 'member'];
  for (const id of people) await new Session(server.base).signup(id, `Name ${id}`, `${id}@example.com`);
  const sessions = {}; for (const id of people) { sessions[id] = await new Session(server.base).login(id); await sessions[id].deviceToken(); }
  const boss = sessions.boss; await boss.api('POST', '/orgs', { name: 'acme' });
  for (const id of people.slice(1)) await boss.api('POST', '/orgs/acme/members', { loginId: id, role: id === 'chief' ? 'admin' : 'member' });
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
  await create('api', 'PRIVATE'); await create('closed', 'PROTECTED');
  await boss.api('POST', '/owners/acme/projects/api/issues', { issues: [{ title: '팀이 닫을 이슈', body: '본문' }] });
  await boss.api('PATCH', '/owners/acme/projects/closed', { isCodeAccessibleMemberOnly: true }); await boss.api('POST', '/owners/acme/projects/closed/members', { loginId: 'member', role: 'member' });

  const team = (name, id, grants, all = null) => [
    `insert into team(organization_id, name, all_projects_permission, notifications_enabled, created_date) values ((select id from organization where name = 'acme'), '${name}', ${all ? `'${all}'` : 'null'}, true, current_timestamp)`,
    `insert into team_user(team_id, user_id, "ROLE", created_date) values ((select id from team where name = '${name}'), (select id from n4user where login_id = '${id}'), 'MEMBER', current_timestamp)`,
    ...Object.entries(grants).map(([project, permission]) => `insert into team_project(team_id, project_id, permission, created_date) values ((select id from team where name = '${name}'), (select id from project where name = '${project}'), '${permission}', current_timestamp)`)
  ];
  server.sql([...team('writers', 'writer', { api: 'WRITE', closed: 'WRITE' }), ...team('leads', 'lead', { api: 'ADMIN' }), ...team('roamers', 'roam', {}, 'WRITE'), ...team('readers', 'reader', { closed: 'READ' })].join(';'));

  const pages = {};
  for (const id of people) { const c = await browser.newContext({ viewport: { width: 1280, height: 900 }, locale: 'ko-KR', baseURL: server.base }); await c.addCookies(sessions[id].playwrightCookies()); pages[id] = await c.newPage(); pages[id].setDefaultTimeout(8000); }
  const go = async (id, path) => (await pages[id].goto(path, { waitUntil: 'networkidle' })).status();
  const count = (id, selector) => pages[id].locator(selector).count();
  const text = (id) => pages[id].locator('body').innerText();

  let step = 0;
  /** 장면 하나를 돌리고 [expected]와 견준다. [shown]의 화면을 남긴다. 장면이 오류로 멈춰도 다음 장면을 이어 간다. */
  const scene = async (name, shown, expected, act) => {
    let actual; try { actual = await act(); } catch (e) { actual = `오류: ${String(e.message).split('\n')[0]}`; }
    const ok = JSON.stringify(actual) === JSON.stringify(expected); if (!ok) failed++;
    await pages[shown].screenshot({ path: join(out, `${String(++step).padStart(2, '0')}.png`) }).catch(() => {});
    console.log(`${ok ? '통과' : '실패'}  ${step}. ${name}${ok ? '' : `\n      기대 ${JSON.stringify(expected)}\n      결과 ${JSON.stringify(actual)}`}`);
  };

  await scene('쓰기 팀에게 비공개 프로젝트가 열리고 가입 신청과 탈퇴 단추가 없다. 팀이 없는 조직 구성원은 막힌다', 'writer', { writer: 200, plain: 403, readme: true, enroll: 0, leave: 0 }, async () => {
    const plain = await go('plain', '/acme/api'); const writer = await go('writer', '/acme/api');
    return { writer, plain, readme: await count('writer', '.readme, #readme, .markdown-wrap') > 0, enroll: await count('writer', '.enrollBtn'), leave: await count('writer', '#projectLeaveBtn') };
  });
  await scene('쓰기 팀이 목록에서 남의 이슈를 골라 닫는다', 'writer', { closed: true }, async () => {
    await go('writer', '/acme/api/issues'); await pages.writer.locator('[data-toggle=issue-checkbox]').first().check({ force: true }); await pages.writer.locator('[data-mass-state=CLOSED]').click(); await pages.writer.waitForTimeout(1500);
    await go('writer', '/acme/api/issues?state=closed'); return { closed: (await text('writer')).includes('팀이 닫을 이슈') };
  });
  await scene('설정은 관리 팀에게만 열리고 바꾼 설명이 저장된다', 'lead', { writer: 403, lead: 200, saved: '관리 팀이 바꾼 설명' }, async () => {
    const writer = await go('writer', '/acme/api/settingform'); const lead = await go('lead', '/acme/api/settingform');
    await pages.lead.locator('[name=overview]').fill('관리 팀이 바꾼 설명'); await Promise.all([pages.lead.waitForLoadState('networkidle'), pages.lead.locator('form:has([name=overview]) button[type=submit]').first().click()]); await pages.lead.waitForTimeout(900);
    return { writer, lead, saved: server.sql(`select overview from project where name = 'api'`)[0][0] };
  });
  await scene('쓰기 팀이 git으로 올린 커밋이 화면에 보이고 팀이 없는 사람은 받지도 못한다', 'writer', { writer: { clone: true, push: true }, plain: { clone: false, push: false }, seen: true }, async () => {
    const plain = overGit('plain', 'api'); const writer = overGit('writer', 'api'); await go('writer', '/acme/api/commits');
    return { writer, plain, seen: (await text('writer')).includes('commit by writer') };
  });
  await scene('모든 프로젝트의 팀은 나중에 만든 비공개 프로젝트도 열고 다른 팀은 열지 못한다', 'roam', { roam: 200, writer: 403, push: true }, async () => {
    await create('later', 'PRIVATE'); const writer = await go('writer', '/acme/later'); const roam = await go('roam', '/acme/later');
    return { roam, writer, push: overGit('roam', 'later').push };
  });
  await scene('팀으로 들어온 비공개 프로젝트가 조직 화면과 검색에 나온다', 'writer', { writer: [true, true, true], plain: [false, false, false] }, async () => {
    const seen = async (id) => {
      await go(id, '/organizations/acme'); const home = await count(id, 'a[href="/acme/api"]') > 0;
      await go(id, '/search?keyword=api&searchType=project'); const project = await count(id, '#content-wrap a[href="/acme/api"], .page-wrap-outer a[href="/acme/api"]') > 0;
      await go(id, `/search?keyword=${encodeURIComponent('팀이 닫을')}&searchType=issue`); return [home, project, await count(id, 'a[href*="/acme/api/issue/1"]') > 0];
    };
    const plain = await seen('plain'); return { writer: await seen('writer'), plain };
  });
  await scene('새 이슈의 담당자를 고를 때 팀으로 들어온 사람이 나오고 팀이 없는 조직 구성원은 나오지 않는다', 'boss', { boss: true, writer: true, lead: true, roam: true, plain: false }, async () => {
    await go('boss', '/acme/api/issueform'); await pages.boss.locator('#assignee + .select2 .select2-selection').click(); await pages.boss.locator('.select2-results__option', { hasText: 'Name boss' }).first().waitFor();
    const names = (await pages.boss.locator('.select2-results__option').allInnerTexts()).join('\n');
    return Object.fromEntries(['boss', 'writer', 'lead', 'roam', 'plain'].map((id) => [id, names.includes(`Name ${id}`)]));
  });
  // 읽기 팀으로만 코드를 볼 수 있는 사람은 그룹 공개 프로젝트의 조직 구성원이어도 올리지 못한다(D-178)
  await scene('코드를 구성원에게만 열면 화면과 git이 사람마다 같은 답을 낸다', 'reader', {
    member: [200, true, true], writer: [200, true, true], reader: [200, true, false], roam: [403, false, false], chief: [403, false, false], plain: [403, false, false]
  }, async () => {
    const seen = {};
    for (const id of ['member', 'writer', 'reader', 'roam', 'chief', 'plain']) { const screen = await go(id, '/acme/closed/code'); const { clone, push } = overGit(id, 'closed'); seen[id] = [screen, clone, push]; }
    return seen;
  });
  await scene('포크 단추는 코드를 볼 수 있는 사람에게만, 새 풀 리퀘스트 단추는 만들 수 있는 사람에게만 있다', 'plain', { fork: { member: 1, reader: 1, plain: 0 }, create: { writer: 1, reader: 0 } }, async () => {
    const seen = { fork: {}, create: {} }; for (const id of ['writer', 'reader']) { await go(id, '/acme/closed/pullRequests'); seen.create[id] = await count(id, '.pr-new-wrap a[href$="/newPullRequestForm"]'); }
    for (const id of ['member', 'reader', 'plain']) { await go(id, '/acme/closed'); seen.fork[id] = await count(id, 'a[href$="/newFork"]'); } return seen;
  });
  await scene('코드를 볼 수 없는 사람도 홈의 README와 새 이슈의 템플릿은 본다', 'plain', { code: 403, readme: true, template: '재현 방법' }, async () => {
    const dir = mkdtempSync(join(tmpdir(), 'yona-team-access-template-')); git(dir, 'clone', '-q', remote('boss', 'closed'), '.'); writeFileSync(join(dir, 'ISSUE_TEMPLATE.md'), '재현 방법\n'); git(dir, 'add', '.'); git(dir, 'commit', '-qm', 'template'); git(dir, 'push', '-q', 'origin', 'HEAD'); rmSync(dir, { recursive: true, force: true });
    const code = await go('plain', '/acme/closed/code'); await go('plain', '/acme/closed/issueform'); const template = (await pages.plain.locator('textarea[name=body]').first().inputValue()).trim(); await go('plain', '/acme/closed'); return { code, readme: (await pages.plain.locator('.readme-body').innerText()).includes('closed'), template };
  });
  await scene('코드를 구성원에게만 열면 코드를 볼 수 없는 조직 관리자에게 이슈 템플릿 단추가 없고 주소로도 열리지 않는다', 'chief', { boss: [200, 1, 200], chief: [200, 0, 403], openChief: [200, 1, 200] }, async () => {
    const template = async (id, project) => { const page = await go(id, `/acme/${project}/settingform`); const button = await count(id, '#issueTemplateEdit'); return [page, button, await go(id, `/acme/${project}/postform?issueTemplate=true`)]; };
    const seen = { boss: await template('boss', 'closed'), chief: await template('chief', 'closed'), openChief: await template('chief', 'api') }; await go('chief', '/acme/closed/settingform'); return seen;
  });
  await scene('이슈를 프로젝트에 공유하면 쓰기와 관리 팀의 사람이 열어 보고 읽기 팀과 팀이 없는 사람은 보지 못한다', 'writer', { before: [403, 403, 403, 403], after: { writer: 200, roam: 200, reader: 403, plain: 403 } }, async () => {
    // 공유할 곳으로 고를 수 있는 것은 공개 프로젝트이다(v1.6과 같다)
    await create('private', 'PRIVATE'); await create('site', 'PUBLIC'); server.sql(["update team set all_projects_permission = null where name = 'roamers'", ...Object.entries({ writers: 'WRITE', roamers: 'ADMIN', readers: 'READ' }).map(([team, permission]) => `insert into team_project(team_id, project_id, permission, created_date) values ((select id from team where name = '${team}'), (select id from project where name = 'site'), '${permission}', current_timestamp)`)].join(';'));
    await boss.api('POST', '/owners/acme/projects/private/issues', { issues: [{ title: '공유할 이슈', body: '본문' }] }); const ids = ['writer', 'roam', 'reader', 'plain']; const status = async () => { const all = []; for (const id of ids) all.push(await go(id, '/acme/private/issue/1')); return all; }; const before = await status();
    await go('boss', '/acme/private/issue/1'); await pages.boss.locator('#issue-share-button').click(); await pages.boss.locator('#sharer-list .select2-search__field').fill('site'); await pages.boss.locator('.select2-results__option', { hasText: 'acme/site' }).first().click(); await pages.boss.waitForTimeout(1500);
    const after = await status(); await go('writer', '/acme/private/issue/1'); return { before, after: Object.fromEntries(ids.map((id, i) => [id, after[i]])) };
  });
  // guest는 조직 밖의 사람이다. private의 프로젝트 구성원이고 자기 프로젝트 lib이 있다
  await new Session(server.base).signup('guest', 'Name guest', 'guest@example.com'); const guest = sessions.guest = await new Session(server.base).login('guest'); await guest.deviceToken(); await boss.api('POST', '/owners/acme/projects/private/members', { loginId: 'guest', role: 'member' });
  { const c = await browser.newContext({ viewport: { width: 1280, height: 900 }, locale: 'ko-KR', baseURL: server.base }); await c.addCookies(guest.playwrightCookies()); pages.guest = await c.newPage(); pages.guest.setDefaultTimeout(8000); }
  await scene('팀으로 들어간 공개 프로젝트는 조직 밖의 사람이 보는 사용자 페이지에 나오지 않는다', 'guest', { own: true, plain: true, guest: false }, async () => {
    const joined = async (id) => { await go(id, '/writer?selected=projects'); return (await pages[id].locator('#joinedProjects .project-name').allInnerTexts()).some((name) => name.trim().endsWith('site')); };
    return { own: await joined('writer'), plain: await joined('plain'), guest: await joined('guest') };
  });
  await scene('조직 밖의 구성원이 프로젝트의 공유를 거두면 팀으로 들어온 사람도 이슈를 보지 못한다', 'writer', { before: 200, after: 403 }, async () => {
    const before = await go('writer', '/acme/private/issue/1'); const site = await boss.api('GET', '/owners/acme/projects/site'); await guest.api('DELETE', '/owners/acme/projects/private/issues/1/sharers', { projects: [site.id] }); return { before, after: await go('writer', '/acme/private/issue/1') };
  });
  await scene('보낸 사람도 코드를 볼 수 없게 된 포크의 브랜치는 지우지 못한다', 'lead', { page: 200, denied: 403, branch: true }, async () => {
    await guest.api('POST', '/user/projects', { name: 'lib', scope: 'PUBLIC', vcs: 'GIT' }); const dir = mkdtempSync(join(tmpdir(), 'yona-team-access-fork-')); const url = (id, path) => `http://${id}:${sessions[id].token}@${server.base.slice(7)}/${path}`;
    git(dir, 'init', '-q', '-b', 'master'); writeFileSync(join(dir, 'a.txt'), '1\n'); git(dir, 'add', '.'); git(dir, 'commit', '-qm', 'first'); git(dir, 'push', '-q', url('guest', 'guest/lib'), 'master');
    await boss.api('POST', '/owners/guest/projects/lib/forks', { owner: 'acme', name: 'libfork' }); server.sql("update team set all_projects_permission = 'WRITE' where name = 'leads'");
    git(dir, 'checkout', '-qb', 'topic'); writeFileSync(join(dir, 'a.txt'), '2\n'); git(dir, 'commit', '-qam', 'second'); git(dir, 'push', '-q', url('lead', 'acme/libfork'), 'topic'); rmSync(dir, { recursive: true, force: true });
    await sessions.lead.api('POST', '/owners/guest/projects/lib/pullrequests', { title: '포크의 요청', body: '', fromProject: { owner: 'acme', name: 'libfork' }, fromBranch: 'topic', toBranch: 'master' });
    for (let i = 0; ; i++) { try { await guest.api('POST', '/owners/guest/projects/lib/pullrequests/1/merge', {}); break; } catch (e) { if (i > 20) throw e; await pages.lead.waitForTimeout(500); } }
    await boss.api('PATCH', '/owners/acme/projects/libfork', { isCodeAccessibleMemberOnly: true }); const page = await go('lead', '/guest/lib/pullRequest/1');
    const denied = await pages.lead.evaluate(async () => { const token = document.cookie.split('; ').find((c) => c.startsWith('XSRF-TOKEN='))?.slice(11); return (await fetch('/guest/lib/pullRequest/1/deletefrombranch', { method: 'DELETE', headers: token ? { 'X-XSRF-TOKEN': token } : {} })).status; });
    const refs = execFileSync('git', ['-c', 'credential.helper=', 'ls-remote', url('boss', 'acme/libfork')], { encoding: 'utf8' }); return { page, denied, branch: refs.includes('refs/heads/topic') };
  });
  await scene('풀 리퀘스트를 만들 때 코드를 볼 수 없는 포크는 보내는 곳에 나오지 않는다', 'lead', { page: 200, hidden: 0, open: 1 }, async () => {
    await guest.api('POST', '/owners/guest/projects/lib/members', { loginId: 'lead', role: 'member' }); const page = await go('lead', '/guest/lib/newPullRequestForm'); const listed = () => pages.lead.locator('#fromProjectId option', { hasText: 'libfork' }).count(); const hidden = await listed();
    await boss.api('PATCH', '/owners/acme/projects/libfork', { isCodeAccessibleMemberOnly: false }); await go('lead', '/guest/lib/newPullRequestForm'); return { page, hidden, open: await listed() };
  });
  await scene('커밋할 수 없는 조직 관리자는 README 글을 고칠 수 없고 README 표시가 남는다', 'chief', { member: 1, chief: 0, keys: [true, false], marked: 1, rest: [true, 400], history: false }, async () => {
    await go('member', '/acme/closed/postform?readme=true'); await pages.member.locator('#title input, input#title').first().fill('README'); await Promise.all([pages.member.waitForNavigation({ waitUntil: 'networkidle' }), pages.member.locator('form[enctype] button.ybtn-success').first().click()]);
    const at = '/acme/closed/post/1/editform'; const save = 'form[enctype] button.ybtn-success'; await go('member', at); const member = await count('member', save); await go('chief', at); const chief = await count('chief', save);
    if (chief) await Promise.all([pages.chief.waitForNavigation({ waitUntil: 'networkidle' }), pages.chief.locator(save).first().click()]);
    const keys = []; for (const id of ['member', 'chief']) { await go(id, '/acme/closed/post/1'); await pages[id].keyboard.press('e'); await pages[id].waitForTimeout(1500); keys.push(pages[id].url().endsWith('/editform')); }
    const dir = mkdtempSync(join(tmpdir(), 'yona-team-access-readme-')); git(dir, 'clone', '-q', remote('member', 'closed'), '.'); writeFileSync(join(dir, 'README.md'), '푸시한 README\n'); git(dir, 'commit', '-qam', 'readme'); git(dir, 'push', '-q', 'origin', 'HEAD'); rmSync(dir, { recursive: true, force: true });
    const post = '/owners/acme/projects/closed/posts/1'; const read = (await sessions.member.api('GET', post)).result.body.includes('푸시한 README'); const refused = await sessions.member.api('PATCH', post, { body: '새 글' }).then(() => 200, (e) => Number(/\b(4\d\d)\b/.exec(e.message)?.[1]));
    await go('member', at); await Promise.all([pages.member.waitForNavigation({ waitUntil: 'networkidle' }), pages.member.locator(save).first().click()]); const history = (await pages.member.content()).includes('history-made-by');
    await go('chief', '/acme/closed/posts'); return { member, chief, keys, marked: await pages.chief.locator('.badge', { hasText: 'README' }).count(), rest: [read, refused], history };
  });
  await scene('풀 리퀘스트를 병합하거나 기본 브랜치를 바꾸면 README 글과 검색이 따라온다', 'member', { merged: [true, 1], changed: [true, 1] }, async () => {
    const { boss, member } = sessions; const at = '/owners/acme/projects/closed'; const dir = mkdtempSync(join(tmpdir(), 'yona-team-access-sync-')); git(dir, 'clone', '-q', remote('boss', 'closed'), '.');
    for (const [branch, word] of [['merge-me', '병합한낱말'], ['other', '다른가지낱말']]) { git(dir, 'checkout', '-qb', branch, 'origin/master'); writeFileSync(join(dir, 'README.md'), word); git(dir, 'commit', '-qam', branch); git(dir, 'push', '-q', 'origin', branch); } rmSync(dir, { recursive: true, force: true });
    const shown = async (word) => { const body = (await member.api('GET', `${at}/posts/1`)).result.body.includes(word); await go('member', `/acme/closed/posts?filter=${encodeURIComponent(word)}`); return [body, await pages.member.locator('.badge', { hasText: 'README' }).count()]; };
    const made = await boss.api('POST', `${at}/pullrequests`, { title: '병합', body: '', fromBranch: 'merge-me', toBranch: 'master' }); await boss.api('POST', `${at}/pullrequests/${made.number}/merge`, {}); const merged = await shown('병합한낱말');
    await boss.api('PATCH', at, { defaultBranch: 'other' });
    return { merged, changed: await shown('다른가지낱말') };
  });
  await scene('REST로 만든 여러 줄 이슈의 제목만 화면에서 고치면 본문이 바뀐 것으로 남지 않는다', 'boss', { title: true, history: false }, async () => {
    const { boss } = sessions; const made = await boss.api('POST', '/owners/acme/projects/api/issues', { issues: [{ title: '줄바꿈', body: '첫 줄\n둘째 줄\n셋째 줄' }] }); const at = decodeURIComponent(new URL([made].flat()[0].location, server.base).pathname);
    await go('boss', `${at}/editform`); await pages.boss.locator('#title input, input#title').first().fill('제목만 고침'); await Promise.all([pages.boss.waitForNavigation({ waitUntil: 'networkidle' }), pages.boss.locator('form[enctype] button.ybtn-success').first().click()]);
    return { title: (await text('boss')).includes('제목만 고침'), history: (await pages.boss.content()).includes('history-made-by') };
  });
  await scene('가입을 신청한 뒤 사이트 관리자가 된 사람도 신청을 취소한다', 'plain', { before: 1, after: 0 }, async () => {
    const press = async () => { await pages.plain.locator('li:has(.enrollBtn) button.dropdown-toggle').first().click(); await pages.plain.locator('.enrollBtn').first().click(); await pages.plain.waitForTimeout(1500); };
    const cancel = '.enrollBtn[href$="/cancel/enroll"]'; await go('plain', '/acme/closed'); await press();
    server.sql(`insert into site_admin(admin_id) values ((select id from n4user where login_id = 'plain'))`); await go('plain', '/acme/closed'); const before = await count('plain', cancel);
    await press(); await go('plain', '/acme/closed'); return { before, after: await count('plain', cancel) };
  });
  await scene('팀에서 빼면 다음 요청부터 막힌다', 'writer', { before: 200, after: 403, clone: false }, async () => {
    const before = await go('writer', '/acme/api'); server.sql(`delete from team_user where user_id = (select id from n4user where login_id = 'writer')`);
    return { before, after: await go('writer', '/acme/api'), clone: overGit('writer', 'api').clone };
  });
  console.log(`장면 ${step}개 가운데 ${failed}개가 실패했다`);
} finally { await browser.close(); await server.stop(); rmSync(dataDir, { recursive: true, force: true }); }
process.exit(failed ? 1 : 0);

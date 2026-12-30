// 구성원 판정이 화면에 미치는 결과를 사용자마다 기록한다(X-44 단계 0, yona-v2-wiki/architecture/team-stage-0.md 5.3절).
// 새 데이터 폴더로 서버를 띄우고 조직 하나와 프로젝트 일곱을 심은 뒤, 사용자 8명으로 화면을 돌며 상태 코드와 보이는 링크, 단추, 선택지, 글자를 남긴다.
// 이어서 가입 신청, 탈퇴, 프로젝트 만들기, 역할 바꾸기를 브라우저에서 실제로 누른다.
//
// 실행: node e2e/membership.mjs record --jar <jar> --out <폴더> [--port 19310] [--shots]
//       node e2e/membership.mjs compare <폴더1> <폴더2>
// 기록 중 기대와 다른 것이 있거나 두 결과가 다르면 종료 코드 1이다.
import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { chromium } from 'playwright';
import { ADMIN, startServer } from './lib/server.mjs';
import { Session } from './lib/http.mjs';

const option = (name, fallback) => { const i = process.argv.indexOf(`--${name}`); return i < 0 ? fallback : process.argv[i + 1]; };
const ORG = 'acme';
/** 화면을 기록하는 사용자이다. `anon`은 로그인하지 않은 사람이다. */
const VIEWERS = ['admin', 'orgadmin', 'orgmember', 'manager', 'member', 'other', 'nobody', 'anon'];
/** 조직의 프로젝트이다. `closed`는 비공개이고 `open-closed`는 공개인데 둘 다 코드를 구성원에게만 연다. `side`는 `other`만 구성원인 비공개 프로젝트이다. */
const PROJECTS = [
  { name: 'pub', scope: 'PUBLIC' }, { name: 'prot', scope: 'PROTECTED' }, { name: 'priv', scope: 'PRIVATE' },
  { name: 'closed', scope: 'PRIVATE', codeForMembers: true }, { name: 'open-closed', scope: 'PUBLIC', codeForMembers: true }, { name: 'side', scope: 'PRIVATE', members: { other: 'member' } },
  { name: 'empty', scope: 'PUBLIC', empty: true }, // 저장소가 비어 있으면 복제 주소를 안내하는 화면이 따로 있다
];
const PROJECT_PAGES = ['', '/code', '/commits', '/issues', '/issueform', '/issue/1', '/issue/1/editform', '/posts', '/pullRequests', '/pullRequest/1', '/newPullRequestForm', '/newFork', '/settingform', '/members', '/reviews', '/search?keyword=apple&searchType=issue', '/search?keyword=name&searchType=user'];
const SITE_PAGES = [
  '/', '/projects', '/projects?tab=joined', '/projects?tab=personal', '/projectform', '/_import', '/user/issues', '/user/sidebar?path=/&hash=', '/user/usermenuTabContentList', '/orgs', `/organizations/${ORG}`, `/organizations/${ORG}/issues`,
  `/organizations/${ORG}/pullrequests`, `/organizations/${ORG}/boards`, `/organizations/${ORG}/members`, `/organizations/${ORG}/settingform`, `/organizations/${ORG}/search?keyword=apple&searchType=issue`,
  '/search?keyword=apple&searchType=issue', '/search?keyword=apple&searchType=project', '/search?keyword=apple&searchType=review', '/member', '/other', '/orgadmin', '/migration',
];
const SITE_JSON = ['/migration/projects'];
const JSON_CALLS = ['/assignableUsers', '/assignableUsers?query=m&type=', '/mentionList?mentionType=user&query=', '/mentionList?mentionType=user&query=m', '/mentionList?mentionType=user&number=1&resourceType=issue_post&query='];

/** 커밋 시각을 고정해 커밋 번호가 항상 같게 한다. 번호가 우연히 숫자로만 되면 [steady]가 커밋 번호로 알아보지 못한다. */
const COMMITTED = '2026-01-02T03:04:05Z';
const git = (cwd, ...args) => execFileSync('git', ['-c', 'credential.helper=', '-c', 'user.email=seed@example.com', '-c', 'user.name=Seed', '-c', 'init.defaultBranch=master', ...args], { cwd, encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'], env: { ...process.env, GIT_AUTHOR_DATE: COMMITTED, GIT_COMMITTER_DATE: COMMITTED } }).trim();

async function seed(base) {
  const names = ['founder', 'orgadmin', 'orgmember', 'manager', 'member', 'other', 'nobody'];
  for (const id of names) await new Session(base).signup(id, `Name ${id}`, `${id}@example.com`);
  const founder = await new Session(base).login('founder'); await founder.deviceToken();
  await founder.api('POST', '/orgs', { name: ORG, description: 'apple 조직' });
  await founder.api('POST', `/orgs/${ORG}/members`, { loginId: 'orgadmin', role: 'admin' });
  await founder.api('POST', `/orgs/${ORG}/members`, { loginId: 'orgmember', role: 'member' });
  for (const p of PROJECTS) {
    const P = `/owners/${ORG}/projects/${p.name}`;
    await founder.api('POST', `/orgs/${ORG}/projects`, { name: p.name, description: `apple ${p.name}`, scope: p.scope, vcs: 'GIT' });
    for (const [loginId, role] of Object.entries(p.members ?? { manager: 'manager', member: 'member' })) await founder.api('POST', `${P}/members`, { loginId, role });
    if (p.codeForMembers) await founder.api('PATCH', P, { isCodeAccessibleMemberOnly: true });
    if (p.empty) continue;
    const work = mkdtempSync(join(tmpdir(), 'yona-membership-'));
    try {
      git(work, 'init', '-q'); git(work, 'remote', 'add', 'origin', `http://founder:${founder.token}@${base.replace('http://', '')}/${ORG}/${p.name}`);
      writeFileSync(join(work, 'README.md'), `# ${p.name}\n`); git(work, 'add', '.'); git(work, 'commit', '-qm', 'first'); git(work, 'push', '-q', 'origin', 'HEAD:master');
      git(work, 'checkout', '-q', '-b', 'topic'); writeFileSync(join(work, 'topic.txt'), 'apple\n'); git(work, 'add', '.'); git(work, 'commit', '-qm', 'topic'); git(work, 'push', '-q', 'origin', 'topic');
    } finally { rmSync(work, { recursive: true, force: true }); }
    await founder.api('POST', `${P}/issues`, { issues: [{ title: `apple issue ${p.name}`, body: 'apple body' }] });
    await founder.api('POST', `${P}/pullrequests`, { title: `apple pull ${p.name}`, body: 'apple', fromBranch: 'topic', toBranch: 'master' });
  }
  await founder.api('POST', '/user/projects', { name: 'own', description: 'apple own', scope: 'PRIVATE', vcs: 'GIT' });
  const member = await new Session(base).login('member'); await member.deviceToken();
  await member.api('POST', '/user/projects', { name: 'mine', description: 'apple mine', scope: 'PRIVATE', vcs: 'GIT' });
}

/** 화면마다 달라지는 값(시각, 임의 값, 주소의 포트)을 고정한 글자로 바꾼다. */
const steady = (text) => text.replace(/\s+/g, ' ').trim()
  .replace(/https?:\/\/((?:[\w-]+@)?)localhost:\d+/g, (m, who) => (who ? `//${who}HOST` : '')).replace(/localhost:\d+/g, 'HOST').replace(/\b[0-9a-f]{40}\b/g, 'SHA').replace(/\b[0-9a-f]{7,12}\b(?=.*)/g, (m) => (/\d/.test(m) && /[a-f]/.test(m) ? 'SHORT' : m))
  .replace(/\d{4}-\d{2}-\d{2}([ T]\d{2}:\d{2}(:\d{2})?)?/g, 'DATE').replace(/(오전|오후) ?\d{1,2}:\d{2}(:\d{2})?/g, 'TIME').replace(/방금 전|\d+(초|분|시간|일) 전/g, 'AGO').replace(/[?&]v=[\w.-]+/g, '').replace(/\b(edit|preview)-[A-Za-z0-9]{8}\b/g, '$1-ID');

/** 화면에서 사용자가 할 수 있는 일을 읽는다: 링크, 단추, 폼, 선택지, 본문의 글자. 보이지 않아도 문서에 있으면 담는다. */
const read = () => {
  const text = (e) => (e.innerText || e.textContent || e.value || e.title || e.getAttribute('aria-label') || '').trim();
  const uniq = (list) => [...new Set(list)].sort();
  return {
    links: uniq([...document.querySelectorAll('a[href]')].map((e) => `${e.getAttribute('href')} | ${text(e)}`)),
    buttons: uniq([...document.querySelectorAll('button, input[type=submit], [data-href], [data-action]')].map((e) => `${text(e)} | ${e.getAttribute('data-href') || e.getAttribute('data-url') || ''} | ${e.id}`)),
    forms: uniq([...document.querySelectorAll('form')].map((e) => `${e.method} ${e.getAttribute('action')}`)),
    options: [...document.querySelectorAll('select')].map((e) => `${e.name}: ${[...e.options].map((o) => o.text.trim()).join(', ')}`).sort(),
    fields: uniq([...document.querySelectorAll('input:not([type=hidden]), textarea')].map((e) => `${e.name} ${e.type} ${e.disabled}`)),
    text: document.body?.innerText ?? '',
  };
};
const clean = (v) => (typeof v === 'string' ? steady(v) : Array.isArray(v) ? v.map(clean) : Object.fromEntries(Object.entries(v).map(([k, x]) => [k, clean(x)])));

async function record(jar, out, port, shots) {
  const dataDir = mkdtempSync(join(tmpdir(), 'yona-membership-server-'));
  const failures = [];
  const check = (name, ok, detail = '') => { console.log(`${ok ? '통과' : '실패'}  ${name}${ok ? '' : '  ' + detail}`); if (!ok) failures.push(name); };
  const server = await startServer({ port, dataDir, jar, extraArgs: ['--yona.smtp.mock=true'] });
  const browser = await chromium.launch();
  const result = {};
  try {
    await seed(server.base);
    mkdirSync(out, { recursive: true });
    const contexts = {};
    const recordViewer = async (viewer) => {
      const context = contexts[viewer] = await browser.newContext({ viewport: { width: 1280, height: 900 }, locale: 'ko-KR', baseURL: server.base });
      let session = null;
      if (viewer !== 'anon') { session = await new Session(server.base).login(viewer === 'admin' ? ADMIN.loginId : viewer); await context.addCookies(session.playwrightCookies()); }
      const page = await context.newPage();
      const pages = [...PROJECTS.flatMap((p) => PROJECT_PAGES.map((path) => `/${ORG}/${p.name}${path}`)), ...SITE_PAGES];
      const mine = result[viewer] = {};
      for (const path of pages) {
        const response = await page.goto(path, { waitUntil: 'networkidle' }); // 사이드바의 목록은 화면이 뜬 뒤에 불러온다
        mine[path] = { status: response?.status() ?? 0, at: steady(page.url()), ...clean(await page.evaluate(read)) };
        if (shots) await page.screenshot({ path: join(out, `${viewer}${path.replace(/[^\w-]+/g, '_')}.jpg`), type: 'jpeg', quality: 45 });
      }
      for (const path of [...PROJECTS.flatMap((p) => JSON_CALLS.map((call) => `/${ORG}/${p.name}${call}`)), ...SITE_JSON]) {
        const response = await context.request.get(path, { headers: { Accept: 'application/json' }, maxRedirects: 0 });
        mine[path] = { status: response.status(), body: response.status() === 200 ? steady(await response.text()) : '' };
      }
      if (session) {
        await session.deviceToken();
        for (const path of ['/user/projects', '/user/organizations']) mine[`REST ${path}`] = { body: steady(JSON.stringify(await session.api('GET', path))) };
      }
      console.log(`기록  ${viewer} ${Object.keys(mine).length}건`);
    };
    // 사용자끼리는 서로의 기록에 영향을 주지 않으므로 넷씩 나누어 함께 돈다
    for (let i = 0; i < VIEWERS.length; i += 4) await Promise.all(VIEWERS.slice(i, i + 4).map(recordViewer));

    // 아무것도 보지 않고 같다고 하지 않도록 사용자에 따라 결과가 다른지 본다
    const status = (viewer, path) => result[viewer][path].status;
    check('비공개 프로젝트는 매니저에게 열리고 남에게는 막힌다', status('manager', '/acme/priv') === 200 && status('nobody', '/acme/priv') === 403, `${status('manager', '/acme/priv')} ${status('nobody', '/acme/priv')}`);
    check('보호 프로젝트는 조직 구성원에게 열리고 남에게는 막힌다', status('orgmember', '/acme/prot') === 200 && status('nobody', '/acme/prot') === 403, `${status('orgmember', '/acme/prot')} ${status('nobody', '/acme/prot')}`);
    check('코드를 구성원에게만 열면 구성원은 보고 조직 관리자는 못 본다', status('member', '/acme/closed/code') === 200 && status('orgadmin', '/acme/closed/code') === 403, `${status('member', '/acme/closed/code')} ${status('orgadmin', '/acme/closed/code')}`);
    check('설정은 매니저에게 열리고 구성원에게는 막힌다', status('manager', '/acme/priv/settingform') === 200 && status('member', '/acme/priv/settingform') === 403, `${status('manager', '/acme/priv/settingform')} ${status('member', '/acme/priv/settingform')}`);
    check('참여 중 탭에 구성원인 프로젝트가 있고 남에게는 없다', result.member['/projects?tab=joined'].text.includes('priv') && !result.nobody['/projects?tab=joined'].text.includes('priv'));
    check('조직 관리자만 조직을 소유자로 고른다', result.orgadmin['/projectform'].options.join().includes(ORG) && !result.orgmember['/projectform'].options.join().includes(ORG), result.orgadmin['/projectform'].options.join());

    const save = () => writeFileSync(join(out, 'membership.json'), JSON.stringify(result, null, 1));
    save();

    const emptyPage = (viewer) => result[viewer]['/acme/empty/code'].text; // 복제 주소는 코드를 올릴 수 있는 사람에게 보인다(D-170)
    check('빈 저장소의 복제 주소에 매니저와 구성원의 아이디는 들어가고 조직 관리자와 사이트 관리자의 아이디는 들어가지 않는다', emptyPage('manager').includes('//manager@') && emptyPage('orgadmin').includes('git clone') && !emptyPage('orgadmin').includes('orgadmin@') && !emptyPage('admin').includes('admin@') && emptyPage('member').includes('//member@'), emptyPage('manager').slice(0, 500));

    // 실제로 누른다
    const actions = result.actions = {};
    const open = async (viewer) => { const page = await contexts[viewer].newPage(); page.on('dialog', (d) => d.accept()); return page; };
    const visit = async (page, path) => (await page.goto(path, { waitUntil: 'load' })).status();
    {
      const page = await open('nobody'); await visit(page, '/acme/pub');
      const press = async () => {
        const [response] = await Promise.all([page.waitForResponse((r) => r.url().includes('/enroll')), page.locator('a.enrollBtn').first().evaluate((e) => e.click())]);
        await page.waitForLoadState('load'); return response.status();
      };
      actions.enroll = await press(); await visit(page, '/acme/pub'); actions.enrolledLink = steady(await page.locator('a.enrollBtn').first().getAttribute('href'));
      actions.cancel = await press(); await visit(page, '/acme/pub'); actions.canceledLink = steady(await page.locator('a.enrollBtn').first().getAttribute('href'));
      check('가입을 신청하고 취소한다', actions.enroll === 200 && actions.enrolledLink.includes('/cancel/enroll') && actions.cancel === 200 && !actions.canceledLink.includes('/cancel/'), JSON.stringify(actions));
      await page.close();
    }
    {
      const page = await open('manager'); await visit(page, '/acme/prot/members');
      const role = page.locator("[data-name='roleof-member']");
      actions.roleBefore = steady(await role.locator('.d-label').innerText());
      await role.locator('button, .dropdown-toggle').first().click();
      const [changed] = await Promise.all([page.waitForResponse((r) => r.request().method() === 'POST' && r.url().includes('/member/')), role.locator('li:not(.active) a, li:not(.active)').first().click()]);
      actions.roleChange = changed.status(); await visit(page, '/acme/prot/members'); actions.roleAfter = steady(await page.locator("[data-name='roleof-member'] .d-label").innerText());
      const theirs = await open('member'); actions.settingAfterPromotion = await visit(theirs, '/acme/prot/settingform');
      check('구성원을 매니저로 바꾸면 다음 화면부터 설정이 열린다', result.member['/acme/prot/settingform'].status === 403 && actions.settingAfterPromotion === 200 && actions.roleBefore !== actions.roleAfter, JSON.stringify(actions));
      await page.close(); await theirs.close();
    }
    {
      const page = await open('member'); await visit(page, '/acme/priv');
      await page.locator('#projectLeaveBtn').click(); await page.locator('#leaveBtn').click(); await page.waitForLoadState('load'); await page.waitForTimeout(800);
      actions.afterLeave = await visit(page, '/acme/priv');
      check('탈퇴하면 비공개 프로젝트가 막힌다', actions.afterLeave === 403, String(actions.afterLeave));
      await page.close();
    }
    {
      const page = await open('orgadmin');
      const create = async (name) => { await visit(page, '/projectform'); await page.locator('select[name=owner]').selectOption(ORG, { force: true }); await page.locator('input[name=name]').fill(name); await Promise.all([page.waitForLoadState('load'), page.locator('#newProjectForm button.ybtn-success').first().click()]); await page.waitForTimeout(500); return { at: steady(page.url()), text: steady(await page.locator('body').innerText()) }; };
      const first = await create('fresh'); const second = await create('FRESH');
      actions.created = first.at; actions.duplicated = second.at;
      check('조직 이름으로 프로젝트를 만들고 대소문자만 다른 이름은 거절한다', first.at.endsWith('/acme/fresh') && !second.at.toLowerCase().endsWith('/acme/fresh'), JSON.stringify(actions));
      await page.close();
    }
    save();
  } finally { await browser.close(); await server.stop(); rmSync(dataDir, { recursive: true, force: true }); }
  return failures.length;
}

/** 두 결과를 항목마다 견주어 다른 것을 적는다. 다른 항목의 수를 돌려준다. */
function compare(a, b) {
  const [x, y] = [a, b].map((dir) => JSON.parse(readFileSync(join(dir, 'membership.json'), 'utf8')));
  let count = 0; let different = 0;
  for (const viewer of new Set([...Object.keys(x), ...Object.keys(y)])) for (const path of new Set([...Object.keys(x[viewer] ?? {}), ...Object.keys(y[viewer] ?? {})])) {
    count++;
    const [p, q] = [x[viewer]?.[path], y[viewer]?.[path]];
    if (JSON.stringify(p) === JSON.stringify(q)) continue;
    different++;
    console.log(`다름  ${viewer} ${path}`);
    for (const key of new Set([...Object.keys(Object(p)), ...Object.keys(Object(q))])) if (JSON.stringify(p?.[key]) !== JSON.stringify(q?.[key])) {
      if (Array.isArray(p?.[key]) && Array.isArray(q?.[key])) { for (const v of p[key]) if (!q[key].includes(v)) console.log(`   - ${key}: ${v}`); for (const v of q[key]) if (!p[key].includes(v)) console.log(`   + ${key}: ${v}`); }
      else { const [s, t] = [String(p?.[key]), String(q?.[key])]; let i = 0; while (i < s.length && s[i] === t[i]) i++; console.log(`   ${key}: "${s.slice(Math.max(0, i - 40), i + 80)}" / "${t.slice(Math.max(0, i - 40), i + 80)}"`); }
    }
  }
  console.log(`항목 ${count}개 가운데 ${different}개가 다르다`);
  return different;
}

const mode = process.argv[2];
if (mode === 'record') process.exit(await record(option('jar', null), resolve(option('out', 'report/membership')), Number(option('port', 19310)), process.argv.includes('--shots')) ? 1 : 0);
else if (mode === 'compare') process.exit(compare(process.argv[3], process.argv[4]) ? 1 : 0);
else { console.error('record나 compare를 준다'); process.exit(2); }

// 팀과 한글 이름을 불렀을 때 알림과 링크가 함께 되는지, 편집기의 후보로 고를 수 있는지, 볼 수 없는 사람에게 구성원이 새지 않는지 확인한다(X-44 T5, yona-v2-wiki/architecture/team-stage-5.md 5.2절).
// 한 장면에 되는 사람과 안 되는 사람을 함께 둔다.
//
// 실행: node e2e/team-mention.mjs --jar <jar> [--out 캡처 폴더] [--port 19326]
// 하나라도 어긋나면 종료 코드 1이다.
import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { chromium } from 'playwright';
import { startServer } from './lib/server.mjs';
import { Session } from './lib/http.mjs';

const option = (name, fallback) => { const i = process.argv.indexOf(`--${name}`); return i < 0 ? fallback : process.argv[i + 1]; };
const out = resolve(option('out', 'report/team-mention')); mkdirSync(out, { recursive: true });
const dataDir = mkdtempSync(join(tmpdir(), 'yona-team-mention-'));
const server = await startServer({ port: Number(option('port', 19326)), dataDir, jar: option('jar', null), extraArgs: ['--yona.smtp.mock=true'], sharedDb: true });
const browser = await chromium.launch();
let failed = 0;

try {
  // --- 자료: boss가 조직 관리자이다. 비공개 secret은 crew와 홍길동이 구성원이고 plain은 조직에만 있다. 공개 open은 누구나 본다
  const people = ['boss', 'crew', 'plain', 'stranger', '홍길동', 'late'];
  for (const [i, id] of people.entries()) await new Session(server.base).signup(id, `Name ${id}`, `person${i}@example.com`);
  const sessions = {}; for (const id of people) { sessions[id] = await new Session(server.base).login(id); await sessions[id].deviceToken(); }
  const boss = sessions.boss; await boss.api('POST', '/orgs', { name: 'acme' });
  for (const id of ['crew', 'plain', '홍길동', 'late']) await boss.api('POST', '/orgs/acme/members', { loginId: id, role: 'member' });
  for (const [name, scope] of [['secret', 'PRIVATE'], ['open', 'PUBLIC']]) { await boss.api('POST', '/orgs/acme/projects', { name, scope, vcs: 'GIT' }); await boss.api('POST', `/owners/acme/projects/${name}/issues`, { issues: [{ title: `${name} 이슈`, body: '본문' }] }); }
  for (const id of ['crew', '홍길동']) await boss.api('POST', '/owners/acme/projects/secret/members', { loginId: id, role: 'member' });

  const pages = {};
  for (const id of people) { const c = await browser.newContext({ viewport: { width: 1280, height: 900 }, locale: 'ko-KR', baseURL: server.base }); await c.addCookies(sessions[id].playwrightCookies()); pages[id] = await c.newPage(); pages[id].setDefaultTimeout(8000); }
  const go = async (id, path) => (await pages[id].goto(path, { waitUntil: 'networkidle' })).status();
  const press = async (id, selector) => { await Promise.all([pages[id].waitForNavigation({ waitUntil: 'networkidle' }), pages[id].locator(selector).first().click()]); };
  // 팀을 화면으로 만든다: 읽을 수 있는 crew와 읽을 수 없는 plain이 함께 있다
  await go('boss', '/organizations/acme/teamform'); await pages.boss.locator('#team-form [name=name]').fill('디자인'); await press('boss', '#team-form button[type=submit]');
  for (const id of ['crew', 'plain']) { await pages.boss.locator('#team-add-member .select2-selection').click(); await pages.boss.locator('.select2-results__option', { hasText: `Name ${id}` }).first().click(); await press('boss', '#team-add-member button[type=submit]'); }

  // late는 읽기 팀으로만 들어와 프로젝트를 구독하지 않는다. 구독해서 받는 알림과 불러서 받는 알림을 가린다
  await go('boss', '/organizations/acme/teamform'); await pages.boss.locator('#team-form [name=name]').fill('readers'); await press('boss', '#team-form button[type=submit]'); await pages.boss.locator('#team-add-member .select2-selection').click(); await pages.boss.locator('.select2-results__option', { hasText: 'Name late' }).first().click(); await press('boss', '#team-add-member button[type=submit]');
  await go('boss', '/organizations/acme/teams/readers/projects'); await pages.boss.locator('#team-add-project .select2-selection').click(); await pages.boss.locator('.select2-results__option', { hasText: 'secret' }).first().click(); await press('boss', '#team-add-project button[type=submit]');

  const EDITOR = 'form:has(#dynamic-comment-btn) textarea[name=contents]';
  /** 이슈에 댓글을 올리고 새 댓글을 돌려준다. [write]가 있으면 글자를 직접 치는 대신 그것이 채운다. */
  const comment = async (id, path, text, write) => {
    await go(id, path); const editor = pages[id].locator(EDITOR).last(); if (write) await write(editor); else await editor.fill(text); const written = await editor.inputValue();
    await pages[id].locator('form:has(#dynamic-comment-btn) button[type=submit]').first().click(); await pages[id].waitForTimeout(1500); await go(id, path); return written;
  };
  /** 마지막 댓글의 링크(주소)와 글자이다. */
  const last = async (id) => { const body = pages[id].locator('div[id^="comment-body-"] > .comment-body.markdown-wrap:visible').last(); return { links: await body.locator('a').evaluateAll((all) => all.map((e) => decodeURIComponent(new URL(e.href).pathname))), text: (await body.innerText()).trim() }; };
  /** 사람마다 받은 알림 가운데 본문에 [mark]가 든 것이 있는지이다. */
  const notified = async (mark, ids) => { const result = {}; for (const id of ids) { await go(id, '/'); result[id] = (await pages[id].locator('body').innerText()).includes(mark); } return result; };

  let step = 0;
  /** 장면 하나를 돌리고 [expected]와 견준다. [shown]의 화면을 남긴다. 장면이 오류로 멈춰도 다음 장면을 이어 간다. */
  const scene = async (name, shown, expected, act) => {
    let actual; try { actual = await act(); } catch (e) { actual = `오류: ${String(e.message).split('\n')[0]}`; }
    const ok = JSON.stringify(actual) === JSON.stringify(expected); if (!ok) failed++;
    await pages[shown].screenshot({ path: join(out, `${String(++step).padStart(2, '0')}.png`) }).catch(() => {});
    console.log(`${ok ? '통과' : '실패'}  ${step}. ${name}${ok ? '' : `\n      기대 ${JSON.stringify(expected)}\n      결과 ${JSON.stringify(actual)}`}`);
  };

  await scene('후보에서 한글 팀을 골라 부르면 링크가 되고 읽을 수 있는 구성원에게만 알림이 간다', 'boss', { written: '@acme/디자인 첫째부름', links: ['/organizations/acme/teams/디자인'], notified: { crew: true, plain: false } }, async () => {
    const written = await comment('boss', '/acme/secret/issue/1', null, async (editor) => {
      await editor.click(); await editor.pressSequentially('@디', { delay: 60 }); const item = pages.boss.locator('.mention-menu li', { hasText: 'acme/디자인' }).first(); await item.waitFor(); await pages.boss.screenshot({ path: join(out, '01-menu.png') }); await item.click(); await editor.pressSequentially('첫째부름');
    });
    const { links } = await last('boss'); await pages.boss.screenshot({ path: join(out, '01-link.png') }); return { written, links, notified: await notified('첫째부름', ['crew', 'plain']) };
  });
  await scene('한글 아이디의 사용자를 부르면 링크가 되고 알림이 가며 조사를 붙이면 부르지 않는다', 'boss', { links: ['/홍길동'], notified: { 홍길동: true, crew: false }, glued: [[], { 홍길동: false }] }, async () => {
    await comment('boss', '/acme/secret/issue/1', '@홍길동, 둘째부름'); const { links } = await last('boss'); const first = await notified('둘째부름', ['홍길동', 'crew']);
    await comment('boss', '/acme/secret/issue/1', '@홍길동에게 셋째부름'); return { links, notified: first, glued: [(await last('boss')).links, await notified('셋째부름', ['홍길동'])] };
  });
  await scene('영문 이름은 마침표나 한글이 붙어도 링크와 알림이 되고 메일 주소는 부르지 않는다', 'boss', { dot: [['/crew'], '넷째부름 @Name crew.', true], glued: [['/crew'], '@Name crew님 다섯째부름', true], mail: [false, false] }, async () => {
    const call = async (text, mark) => { await comment('boss', '/acme/secret/issue/1', text); const { links, text: shown } = await last('boss'); return [links, shown, (await notified(mark, ['crew'])).crew]; };
    const dot = await call('넷째부름 @crew.', '넷째부름'); const glued = await call('@crew님 다섯째부름', '다섯째부름'); const [links, , sent] = await call('me@crew 여섯째부름', '여섯째부름'); return { dot, glued, mail: [links.includes('/crew'), sent] };
  });
  await scene('팀의 멘션 알림을 끄면 알림이 가지 않고 후보에도 나오지 않는다', 'boss', { before: true, after: false, notified: { crew: false } }, async () => {
    const offered = async () => { await go('boss', '/acme/secret/issue/1'); const editor = pages.boss.locator(EDITOR).last(); await editor.click(); await editor.pressSequentially('@디', { delay: 60 }); await pages.boss.waitForTimeout(1500); const found = await pages.boss.locator('.mention-menu li', { hasText: 'acme/디자인' }).count() > 0; await editor.fill(''); return found; };
    const before = await offered(); await go('boss', '/organizations/acme/teams/디자인/settings'); await pages.boss.locator('#team-notifications').uncheck(); await press('boss', '#team-settings button[type=submit]');
    const after = await offered(); await comment('boss', '/acme/secret/issue/1', '@acme/디자인 일곱째부름'); return { before, after, notified: await notified('일곱째부름', ['crew']) };
  });
  await scene('조직 밖의 사람에게는 팀이 글자로 보이고 미리 보기에 조직과 팀의 구성원이 나오지 않는다', 'stranger', { member: ['/organizations/acme/teams/디자인'], stranger: [[], true], preview: { crew: true, stranger: [] } }, async () => {
    await go('boss', '/organizations/acme/teams/디자인/settings'); await pages.boss.locator('#team-notifications').check(); await press('boss', '#team-settings button[type=submit]'); await comment('boss', '/acme/open/issue/1', '@acme/디자인 여덟째부름');
    const member = (await (async () => { await go('plain', '/acme/open/issue/1'); return last('plain'); })()).links; await go('stranger', '/acme/open/issue/1'); const { links, text } = await last('stranger');
    const preview = async (id) => pages[id].evaluate(async () => { const token = document.cookie.split('; ').find((c) => c.startsWith('XSRF-TOKEN='))?.slice(11); const r = await fetch('/acme/open/issue/1/commentNotiReceivers', { method: 'POST', headers: { 'Content-Type': 'application/json', Accept: 'application/json', ...(token ? { 'X-XSRF-TOKEN': token } : {}) }, body: JSON.stringify({ comment: '@acme @acme/디자인', parentCommentId: '' }) }); if (!r.ok) return `HTTP ${r.status}`; return (await r.json()).receivers.map((u) => u.loginId); });
    await go('crew', '/acme/open/issue/1'); const seen = await preview('crew'); const hidden = await preview('stranger'); await go('stranger', '/acme/open/issue/1');
    return { member, stranger: [links, text.includes('@acme/디자인')], preview: { crew: Array.isArray(seen) && seen.includes('plain'), stranger: Array.isArray(hidden) ? hidden.filter((id) => id !== 'boss') : hidden } };
  });
  await scene('코드 안의 이름은 부르지 않고 코드 밖의 이름은 부른다', 'boss', { links: ['/홍길동'], late: false, 홍길동: true }, async () => {
    await comment('boss', '/acme/secret/issue/1', '@홍길동 아홉째부름\n\n```\n@late\n```\n그리고 `@late`'); const { links } = await last('boss'); return { links, ...await notified('아홉째부름', ['late', '홍길동']) };
  });
  await scene('게시글을 고치며 새로 부른 사람에게만 알림이 간다', 'boss', { late: true, 홍길동: false }, async () => {
    await go('boss', '/acme/secret/postform'); await pages.boss.locator('#title input').first().fill('공지'); await pages.boss.locator('textarea[name=body]').first().fill('@홍길동 처음'); await pages.boss.locator('form[enctype] button.ybtn-success').first().click(); await pages.boss.waitForURL(/\/post\/\d+/); const path = new URL(pages.boss.url()).pathname;
    await go('홍길동', '/'); await go('boss', `${path}/editform`); await pages.boss.locator('textarea[name=body]').first().fill('@홍길동 @late 열째부름'); await pages.boss.locator('form[enctype] button.ybtn-success').first().click(); await pages.boss.waitForTimeout(2000);
    return notified('열째부름', ['late', '홍길동']);
  });
  await scene('풀 리퀘스트 리뷰의 요약 글에서 부른 사람에게 알림이 간다', 'boss', { late: true, crew: true, plain: false }, async () => {
    const dir = mkdtempSync(join(tmpdir(), 'yona-team-mention-git-')); const git = (...args) => execFileSync('git', ['-c', 'credential.helper=', '-c', 'user.email=s@example.com', '-c', 'user.name=S', ...args], { cwd: dir, stdio: 'pipe', env: { ...process.env, GIT_TERMINAL_PROMPT: '0' } });
    const remote = `http://boss:${boss.token}@${server.base.slice(7)}/acme/secret`; git('init', '-q', '-b', 'master'); writeFileSync(join(dir, 'a.txt'), '1\n'); git('add', '.'); git('commit', '-qm', 'first'); git('push', '-q', remote, 'master'); git('checkout', '-qb', 'feature'); writeFileSync(join(dir, 'a.txt'), '2\n'); git('commit', '-qam', 'second'); git('push', '-q', remote, 'feature'); rmSync(dir, { recursive: true, force: true });
    const made = await boss.api('POST', '/owners/acme/projects/secret/pullrequests', { title: '요청', body: '본문', fromBranch: 'feature', toBranch: 'master' });
    await go('홍길동', `/acme/secret/pullRequest/${made.number ?? made.pullRequest?.number ?? 1}`); await pages.홍길동.locator('#review-form textarea[name=contents]').fill('@late @plain 열한째부름'); await pages.홍길동.locator('#review-form button[type=submit]').click(); await pages.홍길동.waitForTimeout(2000);
    return notified('열한째부름', ['late', 'crew', 'plain']);
  });
  await scene('밑줄로 강조해 부른 사람도 링크가 되고 알림이 간다', 'boss', { links: ['/홍길동'], 홍길동: true, late: false }, async () => {
    await comment('boss', '/acme/secret/issue/1', '_@홍길동_ 열두째부름'); const { links } = await last('boss'); return { links, ...await notified('열두째부름', ['홍길동', 'late']) };
  });
  await scene('목록과 표에서 여러 사람을 부르면 모두 링크가 되고 모두 알림이 간다', 'boss', { links: ['/홍길동', '/late', '/crew'], 홍길동: true, late: true, crew: true, plain: false }, async () => {
    await comment('boss', '/acme/secret/issue/1', '열셋째부름\n\n- @홍길동\n- 둘째 @late\n\n| 검토 | @crew |\n|---|---|\n| 가 | 나 |'); const { links } = await last('boss'); return { links, ...await notified('열셋째부름', ['홍길동', 'late', 'crew', 'plain']) };
  });
  await scene('풀 리퀘스트의 본문을 고치며 새로 부른 사람에게만 알림이 간다', 'late', { late: true, crew: false }, async () => {
    const write = async (text) => { await go('boss', '/acme/secret/pullRequest/1/editform'); await pages.boss.locator('textarea[name=body]').first().fill(text); await pages.boss.locator('form:has(textarea[name=body]) button[type=submit]').first().click(); await pages.boss.waitForURL(/\/pullRequest\/1$/); };
    await write('@late 열넷째부름'); return notified('열넷째부름', ['late', 'crew']); // crew는 구독자이지만 부르지 않았다
  });
  await scene('REST로 자기 게시글을 고치며 새로 부른 사람에게만 알림이 간다', 'late', { late: true, crew: false }, async () => {
    await go('boss', '/acme/secret/postform'); await pages.boss.locator('#title input').first().fill('REST 공지'); await pages.boss.locator('textarea[name=body]').first().fill('처음'); await pages.boss.locator('form[enctype] button.ybtn-success').first().click(); await pages.boss.waitForURL(/\/post\/\d+/);
    await boss.api('PATCH', `/owners/acme/projects/secret/posts/${new URL(pages.boss.url()).pathname.split('/').pop()}`, { body: '@late 열다섯째부름' }); return notified('열다섯째부름', ['late', 'crew']);
  });
  await scene('이름 바로 뒤에 이슈 번호를 적으면 이슈의 링크만 되고 프로젝트의 구성원을 부르지 않는다', 'boss', { links: ['/acme/open/issue/1'], member: false, called: true }, async () => {
    await boss.api('POST', '/owners/acme/projects/open/members', { loginId: '홍길동', role: 'member' }); await comment('boss', '/acme/open/issue/1', '@acme/open#1 열여섯째부름'); const { links } = await last('boss'); const member = (await notified('열여섯째부름', ['홍길동'])).홍길동;
    await comment('boss', '/acme/open/issue/1', '@acme/open 열일곱째부름'); return { links, member, called: (await notified('열일곱째부름', ['홍길동'])).홍길동 };
  });
  await scene('빗금으로 이어 부른 사람도 모두 링크가 되고 알림이 간다', 'boss', { links: ['/late', '/홍길동'], late: true, 홍길동: true }, async () => {
    await comment('boss', '/acme/secret/issue/1', '@late/@홍길동 열여덟째부름'); const { links } = await last('boss'); return { links, ...await notified('열여덟째부름', ['late', '홍길동']) };
  });
  await scene('이름을 바꾼 프로젝트의 옛 이름을 쓰는 팀은 볼 수 없는 사람에게 그 프로젝트의 링크로 보이지 않는다', 'stranger', { insider: ['/organizations/acme/teams/oldname'], outsider: [] }, async () => {
    await boss.api('POST', '/orgs/acme/projects', { name: 'oldname', scope: 'PUBLIC', vcs: 'GIT' }); await boss.api('PATCH', '/owners/acme/projects/oldname', { name: 'newname' }); await boss.api('POST', '/orgs/acme/teams', { name: 'oldname' });
    await comment('boss', '/acme/open/issue/1', '@acme/oldname 열아홉째부름'); const insider = (await last('boss')).links; await go('stranger', '/acme/open/issue/1'); return { insider, outsider: (await last('stranger')).links };
  });
  await scene('볼 수 없는 한글 이름의 팀을 한글 앞까지 자른 이름의 프로젝트로 잇지 않는다', 'stranger', { insider: ['/organizations/acme/teams/QA팀'], outsider: [] }, async () => {
    await boss.api('POST', '/orgs/acme/projects', { name: 'QA', scope: 'PUBLIC', vcs: 'GIT' }); await boss.api('POST', '/orgs/acme/teams', { name: 'QA팀' });
    await comment('boss', '/acme/open/issue/1', '@acme/QA팀 스무째부름'); const insider = (await last('boss')).links; await go('stranger', '/acme/open/issue/1'); return { insider, outsider: (await last('stranger')).links };
  });
  await scene('댓글에서 자기 팀을 부른 사람은 자기 댓글의 알림을 받지 않는다', 'crew', { boss: true, crew: false }, async () => {
    await boss.api('POST', '/orgs/acme/teams', { name: 'selfcall' }); for (const id of ['boss', 'crew']) await boss.api('PUT', `/orgs/acme/teams/selfcall/members/${id}`, { role: 'member' });
    await comment('crew', '/acme/secret/issue/1', '@acme/selfcall 스물한째부름'); return notified('스물한째부름', ['boss', 'crew']);
  });
  console.log(`장면 ${step}개 가운데 ${failed}개가 실패했다`);
} finally { await browser.close(); await server.stop(); rmSync(dataDir, { recursive: true, force: true }); }
process.exit(failed ? 1 : 0);

// 서버를 다시 시작할 때 옛 자료를 바로잡는 일을 확인한다. README 글의 본문은 저장소의 내용이 된다(I-733). 짧은 이름으로 담긴 풀 리퀘스트의 브랜치가 서버를 다시 시작하면 전체 이름이 되어, 브랜치 삭제 단추가 보이고 겹치는 요청이 막히는지 확인한다(I-706).
//
// 실행: node e2e/branch-names.mjs --jar <jar> [--out 캡처 폴더] [--port 19351]
// 하나라도 어긋나면 종료 코드 1이다.
import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { chromium } from 'playwright';
import { startServer } from './lib/server.mjs';
import { Session } from './lib/http.mjs';

const option = (name, fallback) => { const i = process.argv.indexOf(`--${name}`); return i < 0 ? fallback : process.argv[i + 1]; };
const out = resolve(option('out', 'report/branch-names')); mkdirSync(out, { recursive: true });
const dataDir = mkdtempSync(join(tmpdir(), 'yona-branch-names-'));
const settings = { port: Number(option('port', 19351)), dataDir, jar: option('jar', null), extraArgs: ['--yona.smtp.mock=true'], sharedDb: true };
let server = await startServer(settings); const browser = await chromium.launch(); let failed = 0;
const check = (name, expected, actual) => { const ok = JSON.stringify(expected) === JSON.stringify(actual); if (!ok) failed++; console.log(`${ok ? '통과' : '실패'}  ${name}${ok ? '' : ` 기대 ${JSON.stringify(expected)} 결과 ${JSON.stringify(actual)}`}`); };

try {
  await new Session(server.base).signup('owner', 'Owner', 'owner@example.com'); const owner = await new Session(server.base).login('owner'); await owner.deviceToken();
  await owner.api('POST', '/user/projects', { name: 'web', scope: 'PUBLIC', vcs: 'GIT' });
  const dir = mkdtempSync(join(tmpdir(), 'yona-branch-names-git-')); const git = (...args) => execFileSync('git', args, { cwd: dir, stdio: 'pipe', env: { ...process.env, GIT_TERMINAL_PROMPT: '0' } });
  git('init', '-q', '-b', 'master'); git('config', 'user.name', 'o'); git('config', 'user.email', 'owner@example.com');
  const commit = (name) => { writeFileSync(join(dir, name), name); git('add', '.'); git('commit', '-qm', name); };
  commit('a.txt'); for (const branch of ['done', 'open']) { git('checkout', '-qb', branch, 'master'); commit(`${branch}.txt`); }
  git('push', '-q', `http://owner:${owner.token}@${server.base.slice(7)}/owner/web`, '--all'); rmSync(dir, { recursive: true, force: true });
  const made = {}; for (const branch of ['done', 'open']) made[branch] = await owner.api('POST', '/owners/owner/projects/web/pullrequests', { title: branch, body: '', fromBranch: branch, toBranch: 'master' });
  const at = (branch) => `/owner/web/pullRequest/${made[branch].number}`;
  await owner.api('POST', `/owners/owner/projects/web/pullrequests/${made.done.number}/merge`, {});
  const README = { title: 'README', body: '첫 README' }; const writer = await browser.newContext({ baseURL: server.base, locale: 'ko-KR' }); await writer.addCookies(owner.playwrightCookies()); const form = await writer.newPage();
  await form.goto('/owner/web/postform?readme=true', { waitUntil: 'networkidle' }); await form.locator('#title input, input#title').first().fill(README.title); await form.locator('textarea[name=body]').first().fill(README.body); await Promise.all([form.waitForNavigation({ waitUntil: 'networkidle' }), form.locator('form[enctype] button.ybtn-success').first().click()]); await writer.close();
  const pushed = mkdtempSync(join(tmpdir(), 'yona-readme-utf16-')); const inside = (...args) => execFileSync('git', ['-c', 'user.name=o', '-c', 'user.email=owner@example.com', ...args], { cwd: pushed, stdio: 'pipe', env: { ...process.env, GIT_TERMINAL_PROMPT: '0' } });
  inside('clone', '-q', `http://owner:${owner.token}@${server.base.slice(7)}/owner/web`, '.'); writeFileSync(join(pushed, 'README.md'), Buffer.from('\uFEFF# 안내\n\n이 저장소는 UTF-16으로 저장한 README를 가지고 있습니다.\n', 'utf16le')); inside('add', '.'); inside('commit', '-qm', 'utf16'); inside('push', '-q', 'origin', 'HEAD'); rmSync(pushed, { recursive: true, force: true });
  server.sql("update posting set body = '옛 글' where readme = true");
  server.sql("update pull_request set from_branch = replace(from_branch, 'refs/heads/', ''), to_branch = replace(to_branch, 'refs/heads/', '')");
  await server.stop(); server = await startServer(settings);

  const again = await new Session(server.base).login('owner'); await again.deviceToken();
  const context = await browser.newContext({ viewport: { width: 1280, height: 900 }, locale: 'ko-KR', baseURL: server.base }); await context.addCookies(again.playwrightCookies()); const page = await context.newPage();
  await page.goto('/owner/web/post/1', { waitUntil: 'networkidle' }); check('BOM이 있는 README의 첫 제목이 제목으로 보인다', 1, await page.locator('h1', { hasText: '안내' }).count()); check('README 글이 저장소의 내용을 보인다', true, (await page.locator('.markdown-wrap').first().innerText()).includes('UTF-16으로 저장한 README'));
  await page.goto(at('done'), { waitUntil: 'networkidle' }); await page.screenshot({ path: join(out, '1.png') });
  check('병합된 요청에 보낸 브랜치를 지우는 단추가 있다', true, await page.getByText('브랜치 삭제').first().isVisible().catch(() => false));
  await page.goto(`${at('open')}/editform`, { waitUntil: 'networkidle' }); check('수정 화면이 그 브랜치를 고른 채이다', ['refs/heads/open', 'refs/heads/master'], await page.evaluate(() => ['fromBranch', 'toBranch'].map((id) => document.getElementById(id).value)));
  const status = await again.api('POST', '/owners/owner/projects/web/pullrequests', { title: '또', body: '', fromBranch: 'open', toBranch: 'master' }, { ok: [200, 201, 400, 409, 422] }).then((answer) => (answer?.number ? '만들어짐' : '막힘'), (e) => `오류 ${e.message.slice(0, 80)}`);
  check('같은 두 브랜치의 요청을 또 만들 수 없다', '막힘', status);
} finally { await browser.close(); await server.stop(); rmSync(dataDir, { recursive: true, force: true }); }
process.exit(failed ? 1 : 0);

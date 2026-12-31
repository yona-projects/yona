// 병합된 풀 리퀘스트의 보내는 브랜치는 그 저장소에 올릴 수 있는 사람의 것만 지우는지 확인한다.
// 읽기만 할 수 있는 남의 저장소의 브랜치를 자기 포크로 보내 병합한 사람은 화면에도 REST로도 지우지 못하고, 자기 포크의 브랜치를 보낸 사람은 지운다.
//
// 실행: node e2e/branch-guard.mjs --jar <jar> [--port 19347]
// 하나라도 어긋나면 종료 코드 1이다.
import { execFileSync } from 'node:child_process';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { chromium } from 'playwright';
import { startServer } from './lib/server.mjs';
import { Session } from './lib/http.mjs';

const option = (name, fallback) => { const i = process.argv.indexOf(`--${name}`); return i < 0 ? fallback : process.argv[i + 1]; };
const dataDir = mkdtempSync(join(tmpdir(), 'yona-branch-guard-'));
const server = await startServer({ port: Number(option('port', 19347)), dataDir, jar: option('jar', null), extraArgs: ['--yona.smtp.mock=true'] });
const browser = await chromium.launch(); const work = mkdtempSync(join(tmpdir(), 'yona-branch-guard-git-')); let failed = 0;
const check = (name, expected, actual) => { const ok = JSON.stringify(expected) === JSON.stringify(actual); if (!ok) failed++; console.log(`${ok ? '통과' : '실패'}  ${name}${ok ? '' : ` 기대 ${JSON.stringify(expected)} 결과 ${JSON.stringify(actual)}`}`); };

try {
  const people = {}; for (const id of ['owner', 'reader']) { await new Session(server.base).signup(id, `Name ${id}`, `${id}@example.com`); people[id] = await new Session(server.base).login(id); await people[id].deviceToken(); }
  const { owner, reader } = people; const git = (...args) => execFileSync('git', ['-c', 'credential.helper=', '-c', 'user.email=s@example.com', '-c', 'user.name=S', ...args], { cwd: work, stdio: 'pipe', env: { ...process.env, GIT_TERMINAL_PROMPT: '0' } });
  const remote = (id, path) => `http://${id}:${people[id].token}@${server.base.slice(7)}/${path}`;
  await owner.api('POST', '/user/projects', { name: 'app', scope: 'PUBLIC', vcs: 'GIT' });
  git('init', '-q', '-b', 'master'); writeFileSync(join(work, 'a.txt'), 'a'); git('add', '.'); git('commit', '-qm', 'first'); git('push', '-q', remote('owner', 'owner/app'), 'master');
  await reader.api('POST', '/owners/owner/projects/app/forks', { owner: 'reader', name: 'copy' });
  writeFileSync(join(work, 'release.txt'), 'r'); git('add', '.'); git('commit', '-qm', 'release'); git('push', '-q', remote('owner', 'owner/app'), 'HEAD:refs/heads/release'); git('push', '-q', remote('reader', 'reader/copy'), 'HEAD:refs/heads/topic');
  const context = await browser.newContext({ baseURL: server.base }); await context.addCookies(reader.playwrightCookies()); const page = await context.newPage(); const buttons = async (path) => { await page.goto(path, { waitUntil: 'networkidle' }); return page.locator('[data-request-uri$=deletefrombranch], [href$=deletefrombranch], [data-href$=deletefrombranch]').count(); };
  const merged = async (who, [owned, name], from, branch) => {
    // REST는 구성원이 아닌 저장소에서 보내지 못하게 하지만 화면의 요청은 받으므로 화면으로 보낸다
    const id = async (o, n) => (await who.api('GET', `/owners/${o}/projects/${n}`)).id; await page.goto(`/${owned}/${name}`, { waitUntil: 'networkidle' });
    const sent = await page.evaluate((async ({ path, form }) => { const token = decodeURIComponent((document.cookie.match(/XSRF-TOKEN=([^;]+)/) ?? [])[1] ?? ''); return (await fetch(path, { method: 'POST', headers: { 'X-XSRF-TOKEN': token }, body: new URLSearchParams(form) })).status; }), { path: '/reader/copy/pullRequests', form: { fromProjectId: await id(from.owner, from.name), toProjectId: await id(owned, name), fromBranch: `refs/heads/${branch}`, toBranch: 'refs/heads/master', title: branch, body: '' } });
    const [made] = (await who.api('GET', `/owners/${owned}/projects/${name}/pullrequests?state=all`)).items; if (!made) throw new Error(`풀 리퀘스트를 만들지 못했다: ${sent}`);
    const at = `/owners/${owned}/projects/${name}/pullrequests/${made.number}`; for (let i = 0; ; i++) { try { await people[owned].api('POST', `${at}/merge`, {}); break; } catch (e) { if (i > 20) throw e; await new Promise((done) => setTimeout(done, 500)); } }
    return { at, page: `/${owned}/${name}/pullRequest/${made.number}` };
  };
  const status = async (who, path) => (await fetch(`${server.base}/-_-api/v1${path}`, { method: 'DELETE', headers: { Authorization: `token ${who.token}` } })).status;
  const alive = (path, branch) => String(git('ls-remote', remote('owner', path), `refs/heads/${branch}`)).includes(branch);

  const stolen = await merged(reader, ['reader', 'copy'], { owner: 'owner', name: 'app' }, 'release');
  check('남의 저장소의 브랜치: 단추, REST, 브랜치', [0, 403, true], [await buttons(stolen.page), await status(reader, `${stolen.at}/fromBranch`), alive('owner/app', 'release')]);
  const honest = await merged(reader, ['owner', 'app'], { owner: 'reader', name: 'copy' }, 'topic');
  check('자기 포크의 브랜치: 단추', 1, await buttons(honest.page)); await page.locator('[data-request-uri$=deletefrombranch], [href$=deletefrombranch], [data-href$=deletefrombranch]').first().click(); await page.waitForTimeout(1500);
  check('자기 포크의 브랜치: 화면에서 지움', false, alive('reader/copy', 'topic'));
  // 받는 쪽의 관리자가 남의 포크가 보내는 브랜치를 바꾸지 못한다. 바꾸어 병합하면 보낸 사람이 내놓지 않은 브랜치를 지울 수 있다
  writeFileSync(join(work, 'b.txt'), 'b'); git('add', '.'); git('commit', '-qm', 'more'); git('push', '-q', remote('reader', 'reader/copy'), 'HEAD:refs/heads/offered', 'HEAD:refs/heads/private-work');
  const made = await reader.api('POST', '/owners/owner/projects/app/pullrequests', { title: '보내기', body: '', fromProject: { owner: 'reader', name: 'copy' }, fromBranch: 'offered', toBranch: 'master' });
  const patch = async (body) => (await fetch(`${server.base}/-_-api/v1/owners/owner/projects/app/pullrequests/${made.number}`, { method: 'PATCH', headers: { Authorization: `token ${owner.token}`, 'Content-Type': 'application/json' }, body: JSON.stringify(body) })).status;
  check('받는 쪽의 관리자: 브랜치 바꾸기, 제목 고치기', [403, 200], [await patch({ fromBranch: 'private-work' }), await patch({ title: '고친 제목' })]);
} finally { await browser.close(); await server.stop(); rmSync(work, { recursive: true, force: true }); rmSync(dataDir, { recursive: true, force: true }); }
process.exit(failed ? 1 : 0);

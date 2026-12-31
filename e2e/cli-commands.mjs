// yona-cli의 명령을 실제 서버에 차례로 돌려 정상 응답을 모두 받아들이는지 확인한다. CLI의 시험은 가짜 서버를 쓰므로, 가짜의 답이 서버와 다르면 여기서 드러난다.
// 실행: [YONA_CLI_DIR=yona-cli 저장소] node e2e/cli-commands.mjs --jar <jar> [--port 19346]
import { execFileSync, spawnSync } from 'node:child_process';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { ADMIN, startServer } from './lib/server.mjs';
import { Session } from './lib/http.mjs';

const option = (name, fallback) => { const i = process.argv.indexOf(`--${name}`); return i < 0 ? fallback : process.argv[i + 1]; };
const dataDir = mkdtempSync(join(tmpdir(), 'yona-cli-commands-')); const cli = join(dataDir, 'yona');
execFileSync('go', ['build', '-o', cli, '.'], { cwd: process.env.YONA_CLI_DIR || join(dirname(fileURLToPath(import.meta.url)), '..', '..', 'yona-cli'), stdio: 'inherit' });
const server = await startServer({ port: Number(option('port', 19346)), dataDir, jar: option('jar', null), extraArgs: ['--yona.smtp.mock=true'] });
let failed = 0; let count = 0;

try {
  for (const id of ['boss', 'crew']) await new Session(server.base).signup(id, `Name ${id}`, `${id}@example.com`);
  const boss = await new Session(server.base).login('boss'); await boss.deviceToken('repo user admin:org admin:gpg_key admin:ssh_key admin:deploy_key'); const work = mkdtempSync(join(dataDir, 'work-'));
  const env = { ...process.env, GIT_TERMINAL_PROMPT: '0', GIT_CONFIG_GLOBAL: join(dataDir, 'gitconfig'), YONA_CLI_CONFIG_DIR: join(dataDir, 'cli') };
  const git = (...args) => execFileSync('git', ['-c', 'user.email=s@example.com', '-c', 'user.name=S', ...args], { cwd: work, stdio: 'pipe', env });
  /** 명령을 돌린다. 성공해야 하고 [expected]가 있으면 출력에 있어야 한다. */
  const run = (args, expected = '') => {
    count++; const r = spawnSync(cli, args, { cwd: work, encoding: 'utf8', env }); const text = r.stdout + r.stderr; const ok = r.status === 0 && text.includes(expected);
    if (!ok) { failed++; console.log(`실패  yona ${args.join(' ')}\n      ${text.trim().split('\n').slice(0, 4).join('\n      ')}`); } return r.stdout;
  };

  run(['auth', 'login', '--server', server.base, '--token', boss.token], 'boss');
  run(['org', 'create', 'acme', '--description', '설명']); run(['org', 'edit', 'acme', '--description', '바꿈']); run(['org', 'view', 'acme'], '바꿈'); run(['org', 'list'], 'acme');
  run(['project', 'create', 'acme/web'], 'acme/web'); run(['project', 'create', 'Boss/own']); run(['project', 'edit', 'acme/web', '--overview', '개요']); run(['project', 'view', 'acme/web'], '개요'); run(['project', 'list', 'acme'], 'web');
  git('init', '-q', '-b', 'master'); git('remote', 'add', 'origin', `${server.base}/acme/web`); writeFileSync(join(work, 'a.txt'), '1\n'); git('add', '.'); git('commit', '-qm', 'first'); git('push', '-q', 'origin', 'master');
  git('tag', 'v1'); git('push', '-q', 'origin', 'v1'); git('checkout', '-qb', 'feature'); writeFileSync(join(work, 'a.txt'), '2\n'); git('commit', '-qam', 'second'); git('push', '-q', 'origin', 'feature');
  run(['label', 'create', '--name', 'bug', '--color', '#ff0000', '--category', '종류']); run(['label', 'list'], 'bug'); run(['tag', 'list'], 'v1'); run(['tag', 'delete', 'v1']); run(['tag', 'create', 'v2', '--target', 'master', '--message', '글']);
  const extra = JSON.parse(run(['label', 'list', '--json', 'id,labelName'])); run(['label', 'edit', String(extra[0].id), '--name', 'bug', '--color', '#00ff00', '--category', '종류']); run(['label', 'create', '--name', 'temp', '--color', '#0000ff', '--category', '종류']); run(['label', 'delete', String(JSON.parse(run(['label', 'list', '--json', 'id,labelName'])).find((l) => l.labelName === 'temp').id)]);
  run(['issue', 'create', '--title', '첫 이슈', '--body', '본문', '--label', 'bug', '-R', 'acme/web'], '#1'); run(['issue', 'list'], '첫 이슈'); run(['issue', 'view', '1'], '본문'); run(['issue', 'edit', '1', '--title', '고침', '--assignee', 'boss']);
  run(['issue', 'comment', '1', '--body', '댓글']); run(['issue', 'close', '1']); run(['issue', 'reopen', '1']); run(['issue', 'status']); run(['issue', 'transfer', '1', '--to', 'boss/own']);
  run(['pr', 'create', '--title', '요청', '--body', '본문', '--from', 'acme/web', '--from-branch', 'feature', '--to-branch', 'master', '-R', 'acme/web'], '#1'); run(['pr', 'list'], '요청'); run(['pr', 'view', '1'], '요청'); for (let i = 0; i < 20 && spawnSync(cli, ['pr', 'diff', '1'], { cwd: work, env }).status !== 0; i++) await new Promise((x) => setTimeout(x, 500)); // 서버가 변경을 계산할 때까지 실패한다
  run(['pr', 'diff', '1'], 'a.txt');
  run(['pr', 'edit', '1', '--title', '고친 요청', '--add-label', 'bug', '--assignee', 'boss']); run(['pr', 'comment', '1', '--body', '의견']); run(['pr', 'review', '1', '--comment', '--body', '리뷰']); run(['pr', 'close', '1']); run(['pr', 'reopen', '1']);
  run(['pr', 'checkout', '1'], 'pr-1'); run(['pr', 'checkout', '1', '--token', boss.token, '--server', server.base], 'pr-1');
  for (let i = 0; ; i++) { const r = spawnSync(cli, ['pr', 'merge', '1'], { cwd: work, encoding: 'utf8', env }); if (r.status === 0) { count++; break; } if (i > 20) { failed++; console.log(`실패  yona pr merge 1\n      ${r.stderr}`); break; } await new Promise((x) => setTimeout(x, 500)); }
  // 충돌이 있는 풀 리퀘스트에는 병합 결과가 없어 서버가 댓글의 커밋을 요구한다. 같은 브랜치로 또 만들면 열려 있는 것을 알린다
  git('checkout', '-q', '-B', 'clash', 'master'); writeFileSync(join(work, 'a.txt'), '3\n'); git('commit', '-qam', 'clash'); git('push', '-q', 'origin', 'clash'); const clash = ['pr', 'create', '--title', '충돌', '--from', 'acme/web', '--from-branch', 'clash', '--to-branch', 'master', '-R', 'acme/web']; run(clash, '#2');
  for (let i = 0; i < 20 && JSON.parse(run(['pr', 'view', '2', '--json', 'isConflict'])).isConflict !== true; i++) { count--; await new Promise((x) => setTimeout(x, 500)); } run(['pr', 'view', '2', '--json', 'isConflict'], 'true'); run(['pr', 'comment', '2', '--body', '리베이스해 주세요']);
  const again = spawnSync(cli, clash, { cwd: work, encoding: 'utf8', env }); count++; if (again.status === 0 || !again.stderr.includes('#2')) { failed++; console.log(`실패  같은 브랜치의 풀 리퀘스트\n      ${again.stderr}`); }
  // 공개 프로젝트의 이슈는 구성원이 아닌 사람도 맡는다. 이름의 대소문자는 가리지 않는다
  run(['project', 'create', 'acme/open', '--scope', 'PUBLIC']); run(['issue', 'create', '--title', '밖의 담당자', '--assignee', 'Crew', '-R', 'acme/open'], '#1'); run(['issue', 'view', '1', '-R', 'acme/open', '--json', 'assignees'], '"crew"'); run(['pr', 'view', '2', '--json', 'mergedAt'], 'null');
  run(['project', 'fork', 'acme/web', '--to-owner', 'boss']);
  run(['wiki', 'create', 'Home', '--content', '첫 글']); run(['wiki', 'edit', 'Home', '--content', '둘째 글']); run(['wiki', 'view', 'Home'], '둘째 글'); run(['wiki', 'list'], 'Home'); run(['wiki', 'history', 'Home']); const [newer, older] = JSON.parse(run(['wiki', 'history', 'Home', '--json', 'id'])).map((r) => r.id); run(['wiki', 'diff', newer, 'Home'], '둘째'); run(['wiki', 'compare', older, newer, 'Home'], '둘째'); run(['wiki', 'create', 'Old', '--content', 'x']); run(['wiki', 'edit', 'Old', '--new-title', 'New']); run(['wiki', 'view', 'New'], 'x'); run(['wiki', 'attach', 'a.txt'], 'uploads/'); run(['wiki', 'file', 'a.txt']); run(['wiki', 'delete', 'Home']);
  run(['search', 'issues', '고침']); run(['api', '/-_-api/v1/search?searchType=issue&keyword=[고 침]'], 'items'); run(['search', 'prs', '요청']); run(['search', 'projects', 'web']); run(['status']);
  run(['admin', 'webhook', 'create', '-R', 'acme/web', '--url', 'https://example.com/hook']); run(['admin', 'webhook', 'list', '-R', 'acme/web'], 'example.com'); const hooks = JSON.parse(run(['admin', 'webhook', 'list', '-R', 'acme/web', '--json', 'id'])); run(['admin', 'webhook', 'delete', String(hooks[0].id), '-R', 'acme/web']); run(['admin', 'permission', 'list', '-R', 'acme/web'], 'boss');
  run(['admin', 'permission', 'add', 'crew', '-R', 'acme/web', '--role', 'member']); run(['admin', 'permission', 'update-role', 'crew', 'manager', '-R', 'acme/web']); run(['admin', 'permission', 'remove', 'crew', '-R', 'acme/web']);
  await boss.api('POST', '/orgs/acme/members', { loginId: 'crew', role: 'member' });
  run(['team', 'create', 'acme/ux']); run(['team', 'member', 'add', 'acme/ux', 'Crew']); run(['team', 'project', 'add', 'acme/ux', 'web', '--permission', 'write']); run(['team', 'edit', 'acme/ux', '--description', '설명']); run(['team', 'view', 'acme/ux'], 'crew'); run(['team', 'list', 'acme'], 'acme/ux');
  run(['team', 'project', 'remove', 'acme/ux', 'web']); run(['team', 'member', 'remove', 'acme/ux', 'crew']); run(['team', 'delete', 'acme/ux', '--yes']); run(['api', '/-_-api/v1/user'], 'boss'); run(['project', 'delete', 'acme/web', '--yes']); run(['auth', 'status'], 'boss'); run(['auth', 'logout']);
  // 백업은 사이트 관리자만 한다. 내려받은 것을 그대로 올려 되돌린다
  const admin = await new Session(server.base).login(ADMIN.loginId ?? 'admin'); await admin.deviceToken('repo site_admin'); const as = ['--server', server.base, '--token', admin.token];
  run(['admin', 'backup', 'export', '-o', 'backup.json', ...as], 'backup.json'); run(['admin', 'backup', 'import', 'backup.json', '--yes', ...as], '복원했습니다');
  console.log(`명령 ${count}개 가운데 ${failed}개가 실패했다`);
} finally { await server.stop(); rmSync(dataDir, { recursive: true, force: true }); }
process.exit(failed ? 1 : 0);

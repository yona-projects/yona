// Yona 서버를 확인 도구용으로 띄우고 내리는 도우미이다. 부트 jar를 H2 파일 DB와 전용 데이터 폴더로 실행한다.
// 첫 실행에는 사이트 비밀 키를 정하는 화면(관리자 계정 입력)이 나오므로 한 번 채우고 다시 시작한다.
import { execFileSync, spawn } from 'node:child_process';
import { createServer } from 'node:net';
import { existsSync, mkdirSync, openSync, readdirSync } from 'node:fs';
import { join, resolve } from 'node:path';

export const ROOT = resolve(new URL('..', import.meta.url).pathname);
const JAVA = process.env.YONA_JAVA || '/usr/lib/jvm/java-25-openjdk-amd64/bin/java';
/**
 * 시험용 관리자 계정이다. 비밀번호는 서버의 새 비밀번호 정책(8자 이상, 흔한 비밀번호와 아이디나 이메일과 같은 값 거절, `PasswordPolicy`)을 통과해야
 * 한다. 옛 값 `pass1234`는 흔한 비밀번호라서 환영 화면이 거절한다(HTTP 400).
 */
export const ADMIN = { loginId: 'admin', password: 'Yona-e2e-Admin-4471', name: 'Admin', email: 'admin@example.com' };

function jarPath(jar) {
  if (jar) return jar;
  const dir = resolve(ROOT, '..', 'build', 'libs');
  const found = readdirSync(dir).find((f) => f.endsWith('.jar') && !f.endsWith('-plain.jar'));
  if (!found) throw new Error('부트 jar가 없다. ./gradlew bootJar를 먼저 실행한다');
  return join(dir, found);
}

/** [port]를 다른 프로세스가 쓰고 있으면 오류를 던진다. 확인하지 않으면 새 서버가 뜨지 못해도 남의 서버가 답해 엉뚱한 서버를 점검한다. */
function requireFreePort(port) {
  return new Promise((done, reject) => {
    const probe = createServer();
    probe.once('error', (e) => reject(new Error(`포트 ${port}를 쓸 수 없다(${e.code}). 이 포트를 쓰는 프로세스를 확인한다`)));
    probe.listen(port, () => probe.close(() => done()));
  });
}

/** 서버가 답할 때까지 기다린다. 띄운 프로세스가 먼저 끝나거나 [timeoutMs]가 지나면 프로세스를 내리고 오류를 던진다. */
async function waitReady(server, base, timeoutMs = 180000) {
  try { await Promise.race([poll(server, base, timeoutMs), server.exited.then((how) => { throw new Error(`서버가 기동 중에 끝났다(${how}). ${server.log}를 확인한다`); })]); }
  catch (e) { await server.stop(); throw e; }
}

async function poll(server, base, timeoutMs) {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end && server.running()) {
    try { const r = await fetch(base + '/', { redirect: 'manual' }); if (r.status < 500) return; } catch { /* 아직 기동 중 */ }
    await new Promise((r) => setTimeout(r, 1500));
  }
  throw new Error('서버가 제때 뜨지 않았다: ' + base);
}

/** H2 파일 DB의 주소이다. [shared]이면 서버가 도는 동안 다른 프로세스도 함께 연다(`AUTO_SERVER`). */
const databaseUrl = (dataDir, shared) => `jdbc:h2:file:${join(dataDir, 'db')};${shared ? 'AUTO_SERVER=TRUE' : 'DB_CLOSE_DELAY=-1'}`;

/** `sharedDb`로 띄운 서버의 DB에 SQL을 실행한다. 조회이면 첫 줄(열 이름)을 뺀 줄을 `|`로 나눠 돌려준다. H2 드라이버는 부트 jar에서 꺼내 쓴다. */
function runSql(dataDir, jar, sql) {
  const lib = join(dataDir, 'h2'); if (!existsSync(lib)) execFileSync('unzip', ['-qoj', jarPath(jar), 'BOOT-INF/lib/h2-*.jar', '-d', lib]);
  const out = execFileSync(JAVA, ['-cp', join(lib, readdirSync(lib)[0]), 'org.h2.tools.Shell', '-url', databaseUrl(dataDir, true), '-user', 'sa', '-password', '', '-sql', sql], { encoding: 'utf8' });
  const lines = out.trim().split('\n'); const end = lines.findIndex((l) => /^\(\d+ rows?, /.test(l));
  return end < 0 ? [] : lines.slice(1, end).map((l) => l.split('|').map((v) => v.trim()));
}

/**
 * 서버 프로세스를 띄운다. `exited`는 프로세스가 끝나면 끝난 까닭(종료 코드나 신호)으로 이행되고, `stop()`은 끝날 때까지 기다린다. 이미 끝난 프로세스이면 바로 돌아온다.
 */
async function spawnServer(port, dataDir, jar, extraArgs = [], sharedDb = false) {
  await requireFreePort(port);
  mkdirSync(dataDir, { recursive: true });
  const logFile = join(dataDir, 'server.log'); const log = openSync(logFile, 'a');
  const child = spawn(JAVA, ['-Xmx1g', '-jar', jarPath(jar), `--server.port=${port}`, `--yona.data-dir=${dataDir}`, '--yona.git-default-branch=master', '--yona.update.interval=0', ...extraArgs,
    `--spring.datasource.url=${databaseUrl(dataDir, sharedDb)}`], { stdio: ['ignore', log, log], detached: false });
  let running = true;
  const exited = new Promise((done) => {
    child.once('exit', (code, signal) => { running = false; done(signal ? `신호 ${signal}` : `종료 코드 ${code}`); });
    child.once('error', (e) => { running = false; done(e.message); });
  });
  return { exited, log: logFile, running: () => running, stop: async () => { if (running) child.kill(); await exited; } };
}

/**
 * 서버를 시작한다. 데이터 폴더가 처음이면 사이트 비밀 키를 정하고 한 번 다시 시작한다.
 * 돌려주는 `stop()`은 서버를 내린다. `base`는 서버 주소이다. `sharedDb`를 주면 `sql()`로 서버가 도는 동안 DB를 읽고 고칠 수 있다.
 */
export async function startServer({ port = 19191, dataDir = join(ROOT, '.state', 'server'), jar = null, extraArgs = [], sharedDb = false } = {}) {
  const base = `http://localhost:${port}`;
  const first = !existsSync(join(dataDir, 'config', 'secret.properties'));
  let server = await spawnServer(port, dataDir, jar, extraArgs, sharedDb);
  await waitReady(server, base);
  if (first) {
    const body = new URLSearchParams({ loginId: ADMIN.loginId, name: ADMIN.name, email: ADMIN.email, password: ADMIN.password, retypedPassword: ADMIN.password });
    // 환영 화면의 POST도 CSRF 보호를 받는다: 먼저 GET으로 `XSRF-TOKEN` 쿠키를 받아 쿠키와 `X-XSRF-TOKEN` 머리글로 되돌려 보낸다.
    // 기본 관리자 계정은 서버가 뜬 직후 초기 데이터를 넣으면서 만들어지므로 그 전의 요청은 실패한다(500이나 400). 성공은 응답 코드가 아니라
    // 서버가 비밀 키 파일을 썼는지로 판단하고, 아직이면 잠시 뒤 다시 시도한다
    const secretFile = join(dataDir, 'config', 'secret.properties');
    let last = 0;
    for (let i = 0; i < 30 && !existsSync(secretFile); i++) {
      const page = await fetch(base + '/', { redirect: 'manual' });
      const xsrf = (page.headers.getSetCookie?.() ?? []).map((c) => c.split(';')[0]).find((kv) => kv.startsWith('XSRF-TOKEN='));
      const headers = xsrf ? { cookie: xsrf, 'X-XSRF-TOKEN': xsrf.slice('XSRF-TOKEN='.length) } : {};
      last = (await fetch(base + '/', { method: 'POST', headers, body, redirect: 'manual' })).status;
      if (!existsSync(secretFile)) await new Promise((r) => setTimeout(r, 1000));
    }
    if (!existsSync(secretFile)) { await server.stop(); throw new Error(`환영 화면이 관리자 계정을 받아들이지 않았다(마지막 응답 HTTP ${last}). 비밀번호 정책을 확인한다`); }
    await server.stop();
    server = await spawnServer(port, dataDir, jar, extraArgs, sharedDb);
    await waitReady(server, base);
  }
  return { base, dataDir, first, stop: () => server.stop(), sql: (sql) => runSql(dataDir, jar, sql) };
}

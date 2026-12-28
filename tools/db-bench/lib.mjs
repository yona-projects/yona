// 측정 스크립트가 함께 쓰는 도우미이다.
import { readdirSync, statSync } from 'node:fs';
import { join, resolve } from 'node:path';

export const ROOT = resolve(new URL('../..', import.meta.url).pathname);

/** 마지막에 만든 실행 jar이다. 버전은 태그에 따라 달라지므로 이름을 고정하지 않는다. */
export function appJar(dir = join(ROOT, 'build/libs')) {
  let names = [];
  try { names = readdirSync(dir); } catch { /* 아직 빌드하지 않았다 */ }
  const jars = names.filter((n) => /^yona-.*\.jar$/.test(n) && !n.endsWith('-plain.jar')).map((n) => join(dir, n)).sort((a, b) => statSync(b).mtimeMs - statSync(a).mtimeMs);
  if (!jars.length) throw new Error(`${dir}에 실행 jar가 없다. ./gradlew bootJar 를 먼저 실행한다`);
  return jars[0];
}

/** 자식 프로세스가 끝났으면 그 까닭(`종료 코드 1`, `신호 SIGKILL`)이고 아직 살아 있거나 없으면 `null`이다. 신호로 죽은 프로세스는 `exitCode`가 `null`이라 `signalCode`도 본다. */
export function exitReason(child) {
  if (!child) return null;
  if (child.exitCode !== null) return `종료 코드 ${child.exitCode}`;
  return child.signalCode !== null ? `신호 ${child.signalCode}` : null;
}

/** 자식 프로세스를 끝내고 기다린다. 이미 끝난 프로세스는 `exit` 이벤트가 다시 오지 않으므로 기다리지 않는다. */
export async function stop(child) {
  if (!child || exitReason(child)) return;
  const exited = new Promise((r) => child.once('exit', r));
  child.kill();
  await exited;
}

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

/** 자식 프로세스를 끝내고 기다린다. 이미 끝난 프로세스는 `exit` 이벤트가 다시 오지 않으므로 기다리지 않는다. */
export async function stop(child) {
  if (!child || child.exitCode !== null || child.signalCode !== null) return;
  const exited = new Promise((r) => child.once('exit', r));
  child.kill();
  await exited;
}

/**
 * Yona, 21st Century Project Hosting SW
 * <p>
 * Copyright Yona & Yobi Authors & NAVER Corp. & NAVER LABS Corp.
 * https://yona.io
 **/

/**
 * 여러 화면 스크립트가 같이 쓰는 작은 도우미 모음이다(표준 기능 리팩터링 5단계, D-123).
 */
import { register } from "./namespace.js";

/**
 * 연달아 불러도 마지막 호출만 [wait]밀리초 뒤에 한 번 실행하는 함수를 만든다. 직접 `clearTimeout`과 `setTimeout`을 짝지어 쓰던 뒤쪽 지연(trailing debounce)과 같다.
 * 돌려주는 함수의 `cancel()`은 아직 실행하지 않은 호출을 취소한다. 실행할 때의 `this`와 인자는 마지막 호출의 것이다.
 *
 * @param {Function} fn 지연해서 부를 함수
 * @param {number} wait 기다릴 밀리초
 * @returns {Function} 지연 호출 함수(`cancel` 속성을 가진다)
 */
export function debounce(fn, wait) {
  let timer = null;
  const debounced = function (...args) {
    clearTimeout(timer);
    timer = setTimeout(() => {
      timer = null;
      fn.apply(this, args);
    }, wait);
  };
  debounced.cancel = () => {
    clearTimeout(timer);
    timer = null;
  };
  return debounced;
}

/**
 * 연달아 불러도 다음 화면 갱신(`requestAnimationFrame`) 때 마지막 호출만 한 번 실행하는 함수를 만든다. 스크롤처럼 프레임보다 자주 오는
 * 이벤트에서 화면 갱신을 프레임당 한 번으로 줄일 때 쓴다. 실행할 때의 `this`와 인자는 마지막 호출의 것이다.
 *
 * @param {Function} fn 프레임마다 한 번만 부를 함수
 * @returns {Function} 묶인 함수(`cancel` 속성을 가진다)
 */
export function rafThrottle(fn) {
  let frame = 0;
  let lastThis;
  let lastArgs;
  const throttled = function (...args) {
    lastThis = this;
    lastArgs = args;
    if (frame) {
      return;
    }
    frame = requestAnimationFrame(() => {
      frame = 0;
      fn.apply(lastThis, lastArgs);
    });
  };
  throttled.cancel = () => {
    cancelAnimationFrame(frame);
    frame = 0;
  };
  return throttled;
}

/**
 * 서버의 JSON이 준 주소(`/files/12`, `/assets/images/...`)를 화면에서 쓸 수 있는 주소로 바꾼다. JSON의 주소에는 서버를 하위 경로에 올렸을 때의
 * 접두어(`window.yonaContextPath`)가 없으므로 여기서 붙인다. 이미 접두어가 있는 주소, 외부 주소(`https://...`, `//...`), 빈 값은 그대로 돌려준다.
 *
 * @param {string} [url] 서버가 준 주소
 * @returns {string|undefined} 화면에서 쓸 주소
 */
export function serverUrl(url) {
  const context = window.yonaContextPath || "";
  if (!context || !url || !url.startsWith("/") || url.startsWith("//") || url.startsWith(`${context}/`)) {
    return url;
  }
  return context + url;
}

/**
 * 퍼센트 인코딩을 푼다. 올바르지 않은 인코딩(이름에 `%`가 그대로 든 주소 등)이면 받은 글자를 그대로 돌려준다.
 *
 * @param {string} text 주소의 해시나 경로 조각
 * @returns {string} 푼 글자
 */
export function decodeSafely(text) {
  try {
    return decodeURIComponent(text);
  } catch (e) {
    return text;
  }
}

/**
 * 파일 경로를 주소에 넣을 수 있게 `/`로 나눈 조각마다 인코딩한다. 서버의 `UrlPaths.encodeEach`와 같은 일을 한다.
 *
 * @param {string} path 인코딩하지 않은 경로
 * @returns {string} 인코딩한 경로
 */
export function encodePath(path) {
  return path.split("/").map(encodeURIComponent).join("/");
}

/**
 * 새 탭이나 새 창으로 여는 클릭인지 본다. 링크의 클릭을 가로채는 화면은 이런 클릭을 브라우저에 맡긴다.
 *
 * @param {MouseEvent|jQuery.Event} event 클릭 이벤트
 * @returns {boolean} Ctrl, Command, Shift를 누른 클릭이면 참
 */
export function opensNewTab(event) {
  return event.ctrlKey || event.metaKey || event.shiftKey;
}

/**
 * 화면의 내용이 서버와 달라 저장하지 못했을 때의 안내이다. 서버가 JSON으로 이유를 주었으면 함께 보이고, 새로 고치라고 알린다.
 *
 * @param {{statusText: string, responseText: string}} failure 실패한 응답
 * @returns {string} 안내 문구
 */
export function refreshMessage(failure) {
  let reason = "";
  try {
    reason = JSON.parse(failure.responseText).message || "";
  } catch (e) { /* JSON이 아닌 응답(오류 화면, 네트워크 오류)에는 읽을 이유가 없다 */ }
  return `[${failure.statusText || failure.status || "error"}] ${reason}\n\n${Messages("common.refreshPage")}`;
}

/** 프로젝트 이름의 최대 바이트 수(UTF-8)이다. 서버의 `ProjectNameRules.MAX_BYTES`와 같다. */
const PROJECT_NAME_MAX_BYTES = 246;

/**
 * 프로젝트 이름을 쓸 수 없으면 그 이유의 메시지 키를, 쓸 수 있으면 `null`을 돌려준다. 새 프로젝트와 프로젝트 설정이 함께 쓴다.
 * 서버의 `ProjectNameRules`와 같게 본다: 예약어는 대소문자를 가리지 않고, `.wiki`로 끝나는 이름은 위키 저장소와 겹쳐 쓸 수 없으며,
 * 저장소 폴더의 이름이 되므로 길이는 UTF-8 바이트로 센다.
 *
 * @param {string} name 프로젝트 이름
 * @returns {string|null} 메시지 키
 */
export function projectNameError(name) {
  if (!/^[0-9A-Za-z-_\.가-힣]+$/.test(name)) {
    return "project.name.alert";
  }
  if ([".", "..", ".git"].includes(name.toLowerCase()) || /\.wiki$/i.test(name)) {
    return "project.name.reserved.alert";
  }
  return new TextEncoder().encode(name).length > PROJECT_NAME_MAX_BYTES ? "project.name.tooLong" : null;
}

/**
 * 겹쳐 보낼 수 있는 조회에서 마지막 요청의 응답만 쓰게 한다. 요청을 보낼 때 돌려받은 함수를 응답이 왔을 때 불러, 거짓이면 그 응답을 버린다.
 * 요청 없이 부르면 기다리던 응답을 모두 버린다.
 *
 * @example
 * const begin = latestRequest();
 * const isLatest = begin();
 * const data = await yona.http.get(url);
 * if (isLatest()) { show(data); }
 *
 * @returns {function(): function(): boolean} 요청을 시작할 때 부르는 함수
 */
export function latestRequest() {
  let last = 0;
  return () => {
    const mine = ++last;
    return () => mine === last;
  };
}

/** 이탈을 취소했는지 알아보려고 기다리는 시간이다. 떠나기로 했으면 보통 그 안에 `pagehide`가 난다. */
const STAY_CHECK_MS = 1000;
/** 확인창 없이 시작한 이동이 끝나기를 기다리는 시간이다. 느린 서버의 새 화면을 기다리는 동안 풀리지 않게 길게 둔다. */
const NAVIGATION_WAIT_MS = 15000;

/** 화면을 떠날 때까지 잠가 둔 것을 푸는 함수들이다. */
const heldUntilLeave = new Set();

/**
 * 화면을 새로 고치거나 옮기기로 하고 잠가 둔 것을, 떠나지 않게 되면 풀게 맡긴다.
 * 이탈 확인창에서 머무르기로 했거나, 이동이 끝나지 않았거나, 떠난 뒤 뒤로 가기로 되살아난 때에 [release]를 부른다.
 *
 * @param {function()} release 잠금을 푸는 함수
 */
export function releaseIfStayed(release) {
  heldUntilLeave.add(release);
}

function releaseHeld() {
  const releases = [...heldUntilLeave];
  heldUntilLeave.clear();
  releases.forEach((release) => { release(); });
}

let stayCheck;
window.addEventListener("beforeunload", (event) => {
  clearTimeout(stayCheck);
  // 확인창이 떠 있는 동안에는 타이머가 돌지 않는다. 창이 닫힌 뒤부터 시간을 재려고 한 번 거친다
  stayCheck = setTimeout(() => {
    const asked = event.defaultPrevented || Boolean(event.returnValue);
    stayCheck = setTimeout(releaseHeld, asked ? STAY_CHECK_MS : NAVIGATION_WAIT_MS);
  }, 0);
});

window.addEventListener("pagehide", () => { clearTimeout(stayCheck); });
// 뒤로 가기로 돌아오면 브라우저가 떠날 때의 화면을 되살린다
window.addEventListener("pageshow", (event) => {
  if (event.persisted) {
    releaseHeld();
  }
});

/** 응답을 기다리고 있어 다시 보내지 않을 대상이다. */
const pendingTargets = new WeakSet();

/**
 * 같은 대상의 요청이 끝나기 전에는 다시 보내지 않는다. 단추를 두 번 눌러 같은 요청이 두 번 가는 것을 막는다.
 * 요청이 성공하면 화면을 새로 고치거나 옮기는 곳은 [leaves]를 참으로 준다. 새 화면이 열릴 때까지 잠근 채로 두고, 실패하거나 화면을 떠나지 않게 되면 푼다.
 *
 * @param {object} target 잠글 대상(누른 단추나 폼)
 * @param {function(): (Promise|object)} send 요청을 보내고 끝났을 때 이행하는 약속을 돌려주는 함수. 스스로 실패를 처리했으면 `false`로 이행한다
 * @param {boolean} [leaves=false] 성공하면 화면을 떠나는 요청인지
 */
export function sendOnce(target, send, leaves = false) {
  if (pendingTargets.has(target)) {
    return;
  }
  pendingTargets.add(target);
  new Promise((resolve) => { resolve(send()); }).then((result) => {
    const release = () => { pendingTargets.delete(target); };
    if (leaves && result !== false) {
      releaseIfStayed(release);
    } else {
      release();
    }
  }, (failure) => {
    pendingTargets.delete(target);
    // 요청의 실패는 보낸 쪽이 이미 알렸다. 프로그램의 오류는 숨기지 않는다
    if (failure instanceof Error) {
      throw failure;
    }
  });
}

/**
 * 요청이 실패한 상태를 사용자에게 알리는 문구의 키이다.
 *
 * @param {number} status HTTP 상태. 네트워크 오류는 0이다
 * @returns {string} `Messages`에 넘길 키
 */
export function failureKey(status) {
  if (status === 401) {
    return "user.login.alert";
  }
  if (status === 403) {
    return "error.forbidden";
  }
  return status === 404 ? "error.notfound" : "error.internalServerError";
}

/**
 * 요청이 처리되지 않고 로그인 화면이나 2단계 인증 설정 화면으로 넘어갔는지 본다. `fetch`가 이동을 따라가 그 화면을 200으로 받으므로, 상태만 보면 저장된 것처럼 보인다.
 *
 * @param {Response} response `fetch`의 응답
 * @returns {?{status: number, statusText: string, gated: boolean}} 넘어갔으면 대신 알릴 상태(로그인 401, 2단계 인증 403)와 그 까닭, 아니면 `null`
 */
export function gateFailure(response) {
  if (!response.redirected) {
    return null;
  }
  const path = new URL(response.url, window.location.href).pathname;
  if (path.endsWith("/users/loginform")) {
    return { status: 401, statusText: Messages("user.login.alert"), gated: true };
  }
  return path.endsWith("/user/editform/two-factor") ? { status: 403, statusText: Messages("twoFactor.enforced"), gated: true } : null;
}

/**
 * 실패한 요청을 사용자에게 알리는 문구이다. 로그인이나 2단계 인증이 필요해 넘어간 것([gateFailure])이면 언제나 그 까닭이다.
 *
 * @param {{status: number, statusText: string, gated: (boolean|undefined)}} failure 실패한 응답
 * @param {string} [key] 그 밖의 실패에 쓸 문구의 키. 없으면 상태로 고른다([failureKey])
 * @returns {string} 번역한 문구
 */
export function failureMessage(failure, key) {
  return failure.gated ? failure.statusText : Messages(key || failureKey(failure.status));
}

/** 앞 요청이 끝나기를 기다리느라 아직 보내지 않은 저장의 수이다. */
let waitingSaves = 0;
/** 기다리거나 응답을 받지 못한 저장의 수이다. */
let unfinishedSaves = 0;
/** 저장이 모두 끝나기를 기다리는 동안 실패한 것이 있는지이다. */
let saveFailed = false;
/** 저장이 모두 끝나면 부를 함수들이다. */
let onSavesFinished = [];

/**
 * {@link saveInOrder}의 저장이 모두 끝난 뒤에 이행하는 약속을 돌려준다. 남은 것이 없으면 바로 이행한다. 화면을 옮기는 폼을 제출하기 전에 기다리면 고른 것이 사라지지 않는다.
 *
 * @returns {Promise<boolean>} 끝나지 않았던 저장이 모두 성공했으면 참이다. 실패는 저장한 쪽이 알린다
 */
export function savesFinished() {
  return unfinishedSaves === 0 ? Promise.resolve(true) : new Promise((resolve) => { onSavesFinished.push(resolve); });
}

// 아직 보내지 않은 저장은 화면을 떠나면 사라지므로 떠날지 묻는다. 머무르면 순서대로 이어서 보낸다
window.addEventListener("beforeunload", (event) => {
  if (waitingSaves > 0) {
    event.preventDefault();
    event.returnValue = true; // `preventDefault`만으로는 묻지 않는 브라우저가 있다
  }
});

/**
 * 고르는 즉시 저장하는 입력의 요청을 고른 순서대로 하나씩 보낸다. 한꺼번에 보내면 서버가 처리하는 순서가 고른 순서와 달라질 수 있다.
 * 차례를 기다리는 요청이 있을 때 화면을 떠나려 하면 브라우저의 확인창으로 묻는다.
 * 실패하면 서버에 저장된 값으로 되돌린다. 그 사이에 같은 항목을 다시 바꾸었으면 되돌리지 않고 나중 요청의 결과를 따른다.
 *
 * @param {function(*, *, *)} [restore] 되돌릴 항목의 `(키, 저장된 값, 저장하지 못한 값)`을 받아 화면을 고치는 함수
 * @returns {function(Array<{key: *, value: *, before: *}>, function(): (Promise|object)): Promise} 저장 함수. 바뀐 항목(`before`는 바꾸기 전 값)과
 *   요청을 보내는 함수를 받아 응답으로 이행하고, 실패하면 화면을 되돌린 뒤 실패한 응답으로 거부한다
 */
export function saveInOrder(restore) {
  const saved = new Map();
  const lastChange = new Map();
  let previous = null;

  return async function save(changes, send) {
    const mine = {};
    changes.forEach(({ key, before }) => {
      if (!saved.has(key)) {
        saved.set(key, before);
      }
      lastChange.set(key, mine);
    });

    unfinishedSaves++;
    const waiting = previous;
    let finish;
    const current = previous = new Promise((resolve) => { finish = resolve; });
    try {
      if (waiting) {
        waitingSaves++;
        await waiting; // 거부되지 않는다
        waitingSaves--;
      }
      const response = await send();
      changes.forEach(({ key, value }) => saved.set(key, value));
      return response;
    } catch (failure) {
      saveFailed = true;
      changes.forEach(({ key, value }) => {
        if (lastChange.get(key) === mine) {
          restore(key, saved.get(key), value);
        }
      });
      throw failure;
    } finally {
      if (previous === current) {
        previous = null;
      }
      finish();
      unfinishedSaves--;
      if (unfinishedSaves === 0) {
        onSavesFinished.forEach((resolve) => { resolve(!saveFailed); });
        onSavesFinished = [];
        saveFailed = false;
      }
    }
  };
}

/**
 * 입력란의 글을 바꾸고 커서를 쓰던 글자 옆에 그대로 둔다. 올리기와 삭제의 답은 글을 쓰는 중에 올 수 있다. 바뀐 것이 없으면 건드리지 않는다.
 *
 * @param {HTMLTextAreaElement} textarea
 * @param {function(string): string} rewrite 글을 받아 바꾼 글을 돌려주는 함수. 커서 앞과 뒤의 글에도 따로 부른다
 */
export function rewriteText(textarea, rewrite) {
  const text = textarea.value;
  const rewritten = rewrite(text);
  if (rewritten === text) {
    return;
  }
  let at = textarea.selectionStart;
  while (rewrite(text.substring(0, at)) + rewrite(text.substring(at)) !== rewritten) {
    at--; // 커서가 바뀌는 글의 안에 있다. 그 글의 앞까지 물러난다(0이면 언제나 같다)
  }
  const cursor = rewrite(text.substring(0, at)).length;
  textarea.value = rewritten;
  textarea.setSelectionRange(cursor, cursor);
}

register("yona.util", { releaseIfStayed, savesFinished, rewriteText, latestRequest, sendOnce, saveInOrder, debounce, rafThrottle, serverUrl, decodeSafely, encodePath, opensNewTab, failureKey, failureMessage, gateFailure, refreshMessage, projectNameError });

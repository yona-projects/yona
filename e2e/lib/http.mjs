// 서버를 HTTP로 부르는 작은 클라이언트이다: 쿠키 보관, 웹 로그인, 기기 인증으로 토큰 받기, 토큰으로 REST 부르기.
import { ADMIN } from './server.mjs';

export class Session {
  constructor(base) { this.base = base; this.cookies = new Map(); this.token = null; }

  #cookieHeader() { return [...this.cookies].map(([k, v]) => `${k}=${v}`).join('; '); }

  async #fetch(path, { method = 'GET', headers = {}, body, redirect = 'manual' } = {}) {
    const h = { ...headers };
    if (this.cookies.size) h.cookie = this.#cookieHeader();
    // 서버는 `XSRF-TOKEN` 쿠키 값을 `X-XSRF-TOKEN` 머리글로 되돌려 보내야 쓰기 요청을 받는다
    if (method !== 'GET' && this.cookies.has('XSRF-TOKEN') && !h['X-XSRF-TOKEN']) h['X-XSRF-TOKEN'] = this.cookies.get('XSRF-TOKEN');
    if (this.token && !h.Authorization) h.Authorization = `token ${this.token}`;
    const res = await fetch(this.base + path, { method, headers: h, body, redirect });
    for (const c of res.headers.getSetCookie?.() ?? []) { const [kv] = c.split(';'); const i = kv.indexOf('='); this.cookies.set(kv.slice(0, i), kv.slice(i + 1)); }
    return res;
  }

  /**
   * 웹 로그인(세션 쿠키). 다른 화면으로 보내는 응답(3xx)이 아니거나 로그인 폼이나 2단계 화면으로 보내면 실패이다. 잠긴 계정은 들어온 화면으로 돌려보내므로
   * 로그인해야 열리는 화면이 실제로 열리는지까지 확인한다. 실패하면 오류를 던져 익명 세션으로 화면 점검이 이어지지 않게 한다.
   */
  async login(loginId, password = ADMIN.password) {
    await this.#fetch('/users/loginform'); // XSRF-TOKEN 쿠키를 받는다
    const res = await this.#fetch('/users/login', { method: 'POST', body: new URLSearchParams({ loginIdOrEmail: loginId, password }) });
    const location = res.headers.get('location') || '';
    if (res.status < 300 || res.status >= 400 || location.includes('/users/loginform') || location.includes('/users/login/2fa')) throw new Error(`로그인 실패: ${loginId} (HTTP ${res.status}, 이동 ${location || '없음'})`);
    const settings = await this.#fetch('/user/editform');
    if (settings.status !== 200) throw new Error(`로그인 실패: ${loginId} (로그인해야 열리는 화면이 HTTP ${settings.status})`);
    return this;
  }

  /** 웹 가입. 이미 있는 아이디이면 조용히 넘어가고, 그 밖의 거절(CSRF 403, 입력 오류 400 등)은 오류를 던진다. */
  async signup(loginId, name, email, password = ADMIN.password) {
    await this.#fetch('/users/signupform'); // XSRF-TOKEN 쿠키를 받는다
    const res = await this.#fetch('/users/signup', { method: 'POST', body: new URLSearchParams({ loginId, name, email, password, retypedPassword: password }) });
    if (res.status >= 300 && res.status < 400) return;
    if (res.status === 400) {
      const used = await this.#fetch('/user/isUsed?' + new URLSearchParams({ name: loginId }));
      if (used.status === 200 && (await used.json()).isExist === true) return;
    }
    throw new Error(`가입 실패: ${loginId} (HTTP ${res.status})`);
  }

  /** 기기 인증(RFC 8628)으로 개인용 토큰을 받는다. 웹 세션이 로그인되어 있어야 한다. */
  async deviceToken(scope = 'repo read:org write:org admin:org read:repo_hook write:repo_hook admin:repo_hook', clientName = 'yona-e2e') {
    const issued = await (await fetch(this.base + '/-_-api/v1/oauth/device/code', { method: 'POST', body: new URLSearchParams({ client_name: clientName, scope }) })).json();
    const ok = await this.#fetch('/users/device/approve', { method: 'POST', body: new URLSearchParams({ user_code: issued.user_code }) });
    if (ok.status >= 400) throw new Error('기기 승인 실패: ' + ok.status);
    for (let i = 0; i < 20; i++) {
      const r = await fetch(this.base + '/-_-api/v1/oauth/token', { method: 'POST', body: new URLSearchParams({ grant_type: 'urn:ietf:params:oauth:grant-type:device_code', device_code: issued.device_code }) });
      const j = await r.json();
      if (j.access_token) { this.token = j.access_token; return j.access_token; }
      if (j.error === 'slow_down' || j.error === 'authorization_pending') { await new Promise((x) => setTimeout(x, 1200)); continue; }
      throw new Error('토큰 교환 실패: ' + JSON.stringify(j));
    }
    throw new Error('토큰 교환 시간 초과');
  }

  /** 토큰으로 REST(JSON)를 부른다. 실패하면 오류를 던진다(허용 상태는 `ok`). */
  async api(method, path, body, { ok = [200, 201, 204] } = {}) {
    const res = await this.#fetch('/-_-api/v1' + path, { method, headers: body === undefined ? {} : { 'Content-Type': 'application/json' }, body: body === undefined ? undefined : JSON.stringify(body) });
    const text = await res.text();
    if (!ok.includes(res.status)) throw new Error(`${method} ${path} -> ${res.status} ${text.slice(0, 300)}`);
    try { return text ? JSON.parse(text) : null; } catch { return text; }
  }

  /** 토큰으로 REST에 파일 하나를 멀티파트(`file` 항목)로 올린다. 허용 상태는 `ok`이다. */
  async apiUpload(path, fileName, bytes, { ok = [200, 201] } = {}) {
    const form = new FormData();
    form.append('file', new Blob([bytes]), fileName);
    const res = await this.#fetch('/-_-api/v1' + path, { method: 'POST', body: form });
    const text = await res.text();
    if (!ok.includes(res.status)) throw new Error(`POST ${path} -> ${res.status} ${text.slice(0, 300)}`);
    try { return text ? JSON.parse(text) : null; } catch { return text; }
  }

  /** 세션 쿠키를 Playwright 컨텍스트에 심을 형태로 돌려준다. */
  playwrightCookies() { return [...this.cookies].map(([name, value]) => ({ name, value, url: this.base })); }
}

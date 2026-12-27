import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { pageWith, ROOT } from './harness.mjs';

// `.nav` 밖의 탭 목록을 실제 Bootstrap으로 눌러 본다(A-686). 처음 열린 탭의 링크에 active가 없으면 Bootstrap 5가 그 패널을 닫지 않는다.
const read = (f) => fs.readFileSync(path.join(ROOT, 'src/main/resources', f), 'utf8');
const BS = path.join(ROOT, 'src/main/resources/static/assets/bootstrap/js/bootstrap.bundle.min.js');
const list = /<ul class="nav-subtab[\s\S]*?<\/ul>/.exec(read('templates/index/my-project-list.html'))[0];
const panes = ['recentlyVisited', 'watching', 'createdByMe', 'joinmember'];

export const tests = [
  {
    name: '사이드바의 프로젝트 탭을 누르면 그 목록 하나만 열린다',
    async run() {
      const page = await pageWith({ html: `${list.replace(/th:text="[^"]*">/g, '>x')}<div class="tab-content">${panes.map((p, i) => `<ul class="tab-pane${i ? '' : ' active'}" id="${p}"><li>${p}</li></ul>`).join('')}</div>`, stubs: false });
      await page.addScriptTag({ path: BS });
      for (const id of ['createdByMe', 'joinmember', 'recentlyVisited', 'watching']) {
        await page.evaluate((i) => document.querySelector(`a[href="#${i}"]`).click(), id);
        assert.deepEqual(await page.evaluate(() => [...document.querySelectorAll('.tab-pane.active')].map((e) => e.id)), [id]);
      }
      await page.close();
    },
  },
];

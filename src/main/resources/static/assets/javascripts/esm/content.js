/**
 * Yona, 21st Century Project Hosting SW
 * <p>
 * Copyright Yona & Yobi Authors & NAVER Corp. & NAVER LABS Corp.
 * https://yona.io
 **/

/**
 * 문서를 새로 열지 않고 화면의 일부를 바꿔 끼웠을 때, 새로 들어온 요소를 초기화하는 공통 방식이다.
 *
 * 화면 스크립트는 문서가 준비될 때 요소마다 처리기를 단다. 그 뒤에 서버가 준 HTML로 영역을 바꾸면 새 요소에는 처리기가 없다.
 * 그래서 초기화를 {@link onContent}로 등록하고, 영역을 바꾼 쪽은 문서에 붙인 뒤 {@link contentReplaced}를 부른다.
 * 모듈을 불러오지 않는 인라인 스크립트는 문서의 `yona:content-replaced` 이벤트(`detail.root`)를 직접 듣는다.
 */

import { register } from "./namespace.js";

/** 영역을 바꾼 뒤 문서에 보내는 이벤트의 이름이다. */
export const CONTENT_REPLACED = "yona:content-replaced";

/**
 * 초기화 함수를 등록한다. 문서가 준비되면 문서 전체로 한 번 부르고, 그 뒤에는 영역이 바뀔 때마다 바뀐 영역으로 부른다.
 * 함수는 받은 영역의 안쪽 요소만 다뤄야 한다. 영역 밖의 요소에는 이미 처리기가 있다.
 *
 * @param {function((Document|Element)): void} init 받은 영역의 안쪽 요소를 초기화하는 함수
 */
export function onContent(init) {
  $(() => { init(document); });
  document.addEventListener(CONTENT_REPLACED, (event) => { init(event.detail.root); });
}

/**
 * [root] 안쪽이 새 요소로 바뀌었음을 알린다. 계산된 스타일을 읽는 초기화가 있으므로 문서에 붙인 뒤에 부른다.
 *
 * @param {Element} root 바뀐 영역
 */
export function contentReplaced(root) {
  document.dispatchEvent(new CustomEvent(CONTENT_REPLACED, { detail: { root } }));
}

register("yona.content", { CONTENT_REPLACED, onContent, contentReplaced });

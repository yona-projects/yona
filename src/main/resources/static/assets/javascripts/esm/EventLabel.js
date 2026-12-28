/**
 * 이슈와 풀 리퀘스트의 타임라인에서 라벨 이벤트의 글자색을 배경색에 맞춘다. 밝은 라벨에서도 글자가 보이게 한다.
 * 타임라인을 다시 읽으면 새 영역의 라벨에도 한다.
 */

import { onContent } from "./content.js";

onContent((root) => {
    $(root).find(".event > .label").each((i, label) => {
        const $label = $(label);
        $label.removeClass("dimgray white").addClass($yona.getContrastColor($label.css("background-color")));
    });
});

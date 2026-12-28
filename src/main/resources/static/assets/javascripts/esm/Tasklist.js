/**
 * Yona, 21st Century Project Hosting SW
 * <p>
 * Copyright Yona & Yobi Authors & NAVER Corp. & NAVER LABS Corp.
 * https://yona.io
 **/

import { onContent } from "./content.js";
import { refreshMessage } from "./util.js";

/**
 * 원문에서 화면의 체크 상자마다 그 상자가 적힌 줄을 찾는다. 결과의 순서는 화면에 그려진 순서와 같다.
 *
 * 서버가 화면을 그릴 때 쓴 것과 같은 해석기(`marked.js`)로 원문을 나누므로 번호 목록, 인용문, 중첩 목록의 상자를 세고 코드 블록의 예시는 세지 않는다.
 *
 * @param {String} text 마크다운 원문
 * @return {Array<{line: Number, order: Number}|null>} `line`은 0부터 센 줄, `order`는 한 줄에 상자가 여럿일 때의 순서이다. HTML로 직접 적은 상자는 null이다
 */
function findTasks(text) {
    const tasks = [];

    /** 줄과 상관없는 HTML 체크 상자를 센다. 화면의 상자와 순서를 맞추는 데만 쓴다. */
    function countHtml(token) {
        if (token.type === "html") {
            (token.raw.match(/<input\b[^>]*\btype\s*=\s*["']?checkbox\b/gi) || []).forEach(() => { tasks.push(null); });
        }
        if (token.type === "table") {
            [token.header, ...token.rows].flat().forEach((cell) => { cell.tokens.forEach(countHtml); });
        } else {
            (token.tokens || []).forEach(countHtml);
        }
    }

    function walk(tokens, firstLine) {
        let line = firstLine;
        tokens.forEach((token) => {
            if (token.type === "list") {
                let itemLine = line;
                token.items.forEach((item) => {
                    if (item.task) {
                        const itemStart = itemLine;
                        tasks.push({line: itemStart, order: tasks.filter((task) => task && task.line === itemStart).length});
                    }
                    walk(item.tokens, itemLine);
                    itemLine += countLines(item);
                });
            } else if (token.type === "blockquote") {
                walk(token.tokens, line);
            } else {
                countHtml(token);
            }
            line += countLines(token);
        });
    }

    walk(marked.lexer(text), 0);
    return tasks;
}

/**
 * 해석기의 조각이 차지하는 줄바꿈의 수이다. 해석기는 이어진 글 조각을 합칠 때 줄바꿈을 한 번 더 넣는다.
 * 글 조각에는 빈 줄이 들 수 없으므로 겹친 줄바꿈은 하나로 센다.
 */
function countLines(token) {
    const raw = (token.type === "text" || token.type === "paragraph") ? token.raw.replace(/\n{2,}/g, "\n") : token.raw;
    return raw.split("\n").length - 1;
}

/**
 * 한 줄에서 [order]번째 체크 상자의 표시를 바꾼다. 줄 앞의 들여쓰기, 인용 부호, 목록 기호를 차례로 지나며 찾는다.
 *
 * @return {String|null} 바뀐 줄. 상자가 없으면 null
 */
function markLine(line, order, checked) {
    const rxMarker = /[ \t>]*(?:[-+*]|\d{1,9}[.)])[ \t]+(\[[ xX]](?=[ \t]))?/y;
    let match;
    let found = 0;
    while ((match = rxMarker.exec(line))) {
        if (match[1] && found++ === order) {
            const start = rxMarker.lastIndex - match[1].length;
            return line.slice(0, start) + (checked ? "[x]" : "[ ]") + line.slice(start + match[1].length);
        }
    }
    return null;
}

// 본문과 댓글의 체크리스트이다. 타임라인을 다시 읽으면 댓글이 새로 그려지므로 새 영역에도 건다
onContent((root) => {
    const $markdownWrap = $(root).find(".markdown-wrap");
    const inputCheckBox = "input[type='checkbox']";

    checkTasklistDoneCount($markdownWrap);
    disableCheckboxIfNeeds($markdownWrap);

    $markdownWrap.find(inputCheckBox).on("click", async function () {
        const $this = $(this);
        const $form = $this.closest("div[id]").prev().find("form");
        const url = $form.attr("action");
        const $textarea = $form.find("textarea");
        const originalText = $textarea.val();
        const isChecked = $this.prop("checked");
        const $changed = $this.add($this.next().find(inputCheckBox)); // 하위 항목도 함께 바꾼다
        const text = markTasks(originalText, $this.closest(".markdown-wrap").find(inputCheckBox), $changed, isChecked);

        if (text === null) {
            // 원문이 화면과 다르면 어느 줄인지 알 수 없다. 다른 항목을 바꾸지 않도록 저장하지 않는다
            $this.prop("checked", !isChecked);
            $yona.showAlert(Messages("common.refreshPage"));
            return;
        }
        // 하위 항목은 저마다 상태가 다를 수 있으므로 저장하지 못했을 때 되돌릴 값을 하나씩 기억한다
        const before = $changed.get().map((checkbox) => (checkbox === this ? !isChecked : checkbox.checked));
        $changed.prop("checked", isChecked);
        $textarea.val(text);

        try {
            await yona.http.ajax({
                method: "PATCH",
                url: url,
                contentType: "application/json",
                data: JSON.stringify({ content: text, original: originalText }),
                beforeSend: function() {
                    NProgress.start();
                }
            });
        } catch (jqXHR) {
            $changed.each((i, checkbox) => { checkbox.checked = before[i]; });
            if ($textarea.val() === text) { // 그 사이 쓴 글은 지우지 않는다
                $textarea.val(originalText);
            }
            $yona.showAlert(refreshMessage(jqXHR));
            return;
        } finally {
            NProgress.done();
        }
        $textarea.prop("defaultValue", text); // 저장된 내용이므로 쓰던 글로 보지 않는다(타임라인 교체)
        checkTasklistDoneCount($markdownWrap);

    });

    /**
     * 원문에서 [$changed]에 해당하는 상자의 표시를 바꾼다.
     *
     * @return {String|null} 바뀐 원문. 화면의 상자와 원문이 맞지 않으면 null
     */
    function markTasks(text, $all, $changed, isChecked) {
        const tasks = findTasks(text);
        const lines = text.split("\n");

        if (tasks.length !== $all.length) {
            return null;
        }
        for (const checkbox of $changed.get()) {
            const task = tasks[$all.index(checkbox)];
            const marked = task && markLine(lines[task.line], task.order, isChecked);
            if (!marked) {
                return null;
            }
            lines[task.line] = marked;
        }
        return lines.join("\n");
    }

    function checkTasklistDoneCount($target) {
        $target.each(function() {
            const $this = $(this);
            let total = 0;
            let checked = 0;
            $this.find(inputCheckBox).each(function () {
                total++;
                if($(this).prop("checked")) {
                    checked++;
                }
            });
            const $tasklist = $this.prev();
            const percentage = checked / total * 100;
            $tasklist.find(".done-counter").html("(" + checked + "/" + total + ")");
            $tasklist.find(".bar").width(percentage + "%");
            $tasklist.find(".task-title").width(percentage + "%");
            if(total > 0) {
                $tasklist.addClass("task-show");
            }
            if(percentage === 100) {
                $tasklist.find(".bar").removeClass("red").addClass("green");
            } else {
                $tasklist.find(".bar").removeClass("green").addClass("red");
            }
        });
    }

    function disableCheckboxIfNeeds($target){
        $target.each(function() {
            const $this = $(this);
            if($this.data("allowedUpdate") !== true) {
                $this.find(inputCheckBox).each(function () {
                    $(this).prop("disabled", true);
                });
            }
        });
    }

    // See: addTaskListButtonListener() at views/common/scripts.scala.html
});

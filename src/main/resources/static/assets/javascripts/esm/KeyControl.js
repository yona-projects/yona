/**
 * Yona, 21st Century Project Hosting SW
 * <p>
 * Copyright Yona & Yobi Authors & NAVER Corp. & NAVER LABS Corp.
 * https://yona.io
 **/

// 이 파일은 같은 이름에 함수와 정적 멤버를 등록하는 구조라 본문은 그대로 두고 ES 모듈 태그로 불러온다(전역 $yona가 먼저 준비되어 있다).
// Borrowed and modified from https://jsfiddle.net/tovic/rKzs5/
(function () {

    const tabCharacter = '    '; // Use `\t` or multiple space character

    const select = function (start, end, target) {
        target.focus();
        target.setSelectionRange(start, end);
    };

    /**
     * 입력란의 [from, to) 범위를 [text]로 바꾼다.
     *
     * 브라우저의 입력 명령(`execCommand('insertText')`)으로 바꾸면 되돌리기(Ctrl+Z) 기록에 한 번의 편집으로 남고
     * input 이벤트도 온다(GitHub의 서식 단추 모듈도 같은 방식이다, S-03). 값을 직접 바꾸면 되돌리기 기록이 끊긴다.
     * 명령이 없거나 실패하거나 결과가 기대와 다르면 v1.6처럼 값을 직접 바꾼다.
     *
     * @param {HTMLTextAreaElement} target
     * @param {Number} from 바꿀 범위의 시작
     * @param {Number} to 바꿀 범위의 끝(포함하지 않음)
     * @param {String} text 바꿔 넣을 글자
     */
    const replaceRange = function (target, from, to, text) {
        let value = target.value,
            expected = value.substring(0, from) + text + value.substring(to),
            done = false;

        target.focus();
        target.setSelectionRange(from, to);
        try {
            done = (text === '') ? document.execCommand('delete') : document.execCommand('insertText', false, text);
        } catch (e) {
            done = false;
        }
        if (!done || target.value !== expected) {
            target.value = expected;
        }
    };

    window._tab = function (target) {

        const start = target.selectionStart,
            end = target.selectionEnd,
            value = target.value,
            selections = value.substring(start, end).split('\n');

        for (let i = 0, len = selections.length; i < len; ++i) {
            selections[i] = tabCharacter + selections[i];
        }

        replaceRange(target, start, end, selections.join('\n'));

        // re-select text after tabbing
        const selectEnd = (end + (tabCharacter.length * selections.length));
        if (start === end) {
            select(selectEnd, selectEnd, target);
        } else {
            select(start, selectEnd, target);
        }
        target.focus();
    };

    window._untab = function (target) {
        const start = target.selectionStart,
            end = target.selectionEnd,
            value = target.value;

        if (start === end) { // single line

            // lastIndexOf는 음수 자리를 0으로 보므로 맨 앞에서는 찾지 않는다
            const lineStart = start === 0 ? 0 : value.lastIndexOf('\n', start - 1) + 1;

            // 줄 처음의 들여쓰기만 지운다. 들여쓰기가 없으면 글도 커서도 그대로 둔다
            if (value.startsWith(tabCharacter, lineStart)) {
                replaceRange(target, lineStart, lineStart + tabCharacter.length, "");
                const caret = Math.max(lineStart, start - tabCharacter.length);
                select(caret, caret, target);
            }

        } else { // multiline

            const selections = value.substring(start, end).split('\n');
            let edits = 0;

            for (let i = 0, len = selections.length; i < len; ++i) {
                if (selections[i].startsWith(tabCharacter)) {
                    edits++;
                    selections[i] = selections[i].substring(tabCharacter.length);
                }
            }

            replaceRange(target, start, end, selections.join('\n'));

            // re-select text after tabbing
            select(start, (edits > 0 ? end - (tabCharacter.length * edits) : end), target);
        }

        target.focus()
    };
})();

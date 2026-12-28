/**
 * 프로젝트와 조직의 구성원 화면에서 역할을 바꾸는 드롭다운(`ui/Dropdown.js`)의 표시를 서버의 상태와 맞춘다.
 * 드롭다운은 항목을 누르는 순간 표시를 바꾸므로, 요청이 실패하면 저장된 역할로 되돌려야 한다.
 */

import { saveInOrder } from "../util.js";

/** 구성원(드롭다운)마다의 저장 함수이다. */
const savers = new WeakMap();

/** 라벨과 값을 역할 항목 [$role]로 바꾼다. */
function showRole($group, $role) {
  $group.find(".d-label").html($role.html()).find(".dropdown-item").removeClass("dropdown-item").removeAttr("data-action");
  $group.find("li").removeClass("active");
  $role.addClass("active");
  $group.find("input[type='hidden']").val($role.attr("data-value"));
}

/**
 * 고른 역할을 저장한다. 같은 구성원의 요청은 고른 순서대로 하나씩 보내고, 저장하지 못하면 서버에 저장된 역할(`li[data-selected]`)로 되돌린다.
 *
 * @param {jQuery} $apply 누른 역할 항목의 링크
 * @param {object} form `$yona.sendForm`에 넘길 요청(`sURL`, `htData`)과 결과를 받을 `fOnLoad`, `fOnError`
 */
export function saveRole($apply, form) {
  const $group = $apply.closest(".btn-group");
  const role = $apply.closest("li")[0];
  if (!savers.has($group[0])) {
    savers.set($group[0], saveInOrder((key, saved) => {
      if (saved) {
        showRole($group, $(saved));
      }
    }));
  }

  const send = () => new Promise((resolve, reject) => {
    $yona.sendForm({ ...form, "fOnLoad": (...response) => resolve(response), "fOnError": (...failure) => reject(failure) });
  });
  savers.get($group[0])([{ "key": "role", "value": role, "before": $group.find("li[data-selected='true']")[0] }], send).then((response) => {
    $group.find("li").removeAttr("data-selected");
    role.setAttribute("data-selected", "true");
    form.fOnLoad?.(...response);
  }, (failure) => form.fOnError(...failure));
}

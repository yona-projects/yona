/**
 * 프로젝트와 조직의 구성원 화면에서 역할을 바꾸는 드롭다운(`ui/Dropdown.js`)의 표시를 서버의 상태와 맞춘다.
 * 드롭다운은 항목을 누르는 순간 표시를 바꾸므로, 요청이 실패하면 저장된 역할(`li[data-selected]`)로 되돌려야 한다.
 */

/**
 * 역할을 바꾸지 못했을 때 라벨과 값을 마지막으로 저장된 역할로 되돌린다.
 *
 * @param {jQuery} $apply 눌렀던 역할 항목의 링크
 */
export function restoreRole($apply) {
  const $group = $apply.closest(".btn-group");
  const $saved = $group.find("li[data-selected='true']");
  if ($saved.length === 0) {
    return;
  }
  $group.find(".d-label").html($saved.html()).find(".dropdown-item").removeClass("dropdown-item").removeAttr("data-action");
  $group.find("li").removeClass("active");
  $saved.addClass("active");
  $group.find("input[type='hidden']").val($saved.attr("data-value"));
}

/**
 * 바꾼 역할이 저장되었음을 적어 둔다. 다음에 실패하면 이 역할로 되돌린다.
 * 응답이 오기 전에 다른 역할을 또 고를 수 있으므로 화면의 지금 값이 아니라 요청에 실어 보낸 항목을 적는다.
 *
 * @param {jQuery} $apply 요청을 보낼 때 누른 역할 항목의 링크
 */
export function confirmRole($apply) {
  $apply.closest(".btn-group").find("li").removeAttr("data-selected");
  $apply.closest("li").attr("data-selected", "true");
}

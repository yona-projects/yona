package dev.yona.web.issue

import dev.yona.domain.issue.IssueLabel
import dev.yona.domain.issue.IssueLabelStyles
import org.springframework.web.util.HtmlUtils

/**
 * 라벨 이벤트의 값(`분류 - 이름 색`)을 색 상자로 바꾼다. 한 이벤트에 라벨이 여러 개이면 구분자 없이 이어져 있어(v1.6 `IssueApp.massUpdate`,
 * [dev.yona.domain.issue.IssueMassUpdateService.describe]) 프로젝트의 라벨을 앞에서부터 맞춰 나눈다. 이슈와 풀 리퀘스트의 타임라인이 함께 쓴다.
 */
object LabelEventBoxes {

    /** 지금 있는 라벨과 이벤트 값에서 색 앞까지의 부분이다. */
    private class Known(val label: IssueLabel, val head: String)

    /** 형식을 알 수 있는 `분류 - 이름 #색` 하나이다. 지워진 라벨의 이름을 찾는 데 쓴다. */
    private val GONE = Regex("(.+?) - (.+?) #(?:[0-9a-fA-F]{8}|[0-9a-fA-F]{6}|[0-9a-fA-F]{3})")

    private const val MAX_COLOR = 60

    /** [value]를 그린 HTML이다. [labels]에 없는 라벨은 이름만 보이고, 형식을 알 수 없는 부분은 그대로 보인다. */
    fun render(value: String?, labels: List<IssueLabel>): String {
        // 이름이 다른 라벨의 앞부분인 라벨과 헷갈리지 않게 긴 것부터 맞춘다
        val known = labels.map { Known(it, "${it.category?.name} - ${it.name} ") }.sortedByDescending { it.head.length }
        val shown = mutableListOf<String>()
        var rest = value.orEmpty()
        while (rest.isNotEmpty()) {
            val found = known.firstOrNull { rest.startsWith(it.head) }
            if (found != null) {
                shown += box(found.label)
                rest = rest.drop(found.head.length).let { it.drop(colorLength(it, found.label.color, known)) }
            } else {
                val next = (1 until rest.length).firstOrNull { at -> known.any { rest.startsWith(it.head, at) } && endsLabel(rest.take(at)) } ?: rest.length
                shown += gone(rest.take(next))
                rest = rest.drop(next)
            }
        }
        return shown.joinToString(" ")
    }

    /** [text]의 앞에 있는 색의 길이이다. 이벤트를 남긴 뒤에 색을 바꿨을 수 있으므로 지금 색([current])이 아니면 다음 라벨이 시작되거나 글이 끝나는 자리까지의 색을 찾는다. */
    private fun colorLength(text: String, current: String?, known: List<Known>): Int {
        fun ends(length: Int) = length == text.length || known.any { text.startsWith(it.head, length) }
        if (!current.isNullOrEmpty() && text.startsWith(current) && ends(current.length)) return current.length
        val colors = (1..minOf(text.length, MAX_COLOR)).filter { IssueLabelStyles.isColor(text.take(it)) }
        return colors.firstOrNull(::ends) ?: current?.takeIf { it.isNotEmpty() && text.startsWith(it) }?.length ?: colors.lastOrNull() ?: text.length
    }

    /** [text]가 `분류 - 이름 색`으로 끝나 그 뒤에서 다른 라벨이 시작될 수 있는지이다. 지워진 라벨의 분류 이름이 있는 라벨의 분류 이름으로 끝날 때 그 가운데에서 나누지 않게 한다. */
    private fun endsLabel(text: String): Boolean = text.indices.any { text[it] == ' ' && " - " in text.take(it) && IssueLabelStyles.isColor(text.drop(it + 1)) }

    private fun box(label: IssueLabel): String =
        "<div class='label issue-label' style='background-color: ${IssueLabelStyles.safeColor(label.color)}'>${HtmlUtils.htmlEscape(label.name.orEmpty())}</div>"

    private fun gone(text: String): String {
        val several = GONE.findAll(text).toList()
        if (several.isNotEmpty() && several.sumOf { it.value.length } == text.length) return several.joinToString(" ") { HtmlUtils.htmlEscape(it.groupValues[2]) }
        val parts = text.split(" - ")
        if (parts.size != 2) return HtmlUtils.htmlEscape(text)
        val name = parts[1].indices.firstOrNull { parts[1][it] == ' ' && IssueLabelStyles.isColor(parts[1].drop(it + 1)) }?.let(parts[1]::take) ?: parts[1].split(" #")[0]
        return HtmlUtils.htmlEscape(name.trim())
    }
}

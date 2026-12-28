package dev.yona.domain.issue

import dev.yona.domain.comment.IssueComment
import jakarta.persistence.EntityManager
import jxl.Workbook
import jxl.format.Alignment
import jxl.format.Border
import jxl.format.BorderLineStyle
import jxl.format.Colour
import jxl.format.ScriptStyle
import jxl.format.UnderlineStyle
import jxl.format.VerticalAlignment
import jxl.write.DateFormat
import jxl.write.Label
import jxl.write.WritableCellFormat
import jxl.write.WritableFont
import org.springframework.context.MessageSource
import org.springframework.context.i18n.LocaleContextHolder
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Calendar

/**
 * 이슈 목록을 엑셀(xls) 파일로 만든다. v1.6 `Issue.excelFrom`(`app/models/Issue.java:290-400`)에 해당한다.
 *
 * 열은 번호, 상태, 제목, 담당자, 본문, 라벨, 만든 날짜, 마감일, 마일스톤, 주소, 댓글, 댓글 작성자, 댓글 작성 일시이다.
 * 이슈의 댓글은 작성 순서대로 이슈 줄부터 아래로 한 줄씩 이어 쓴다. xls의 한 시트는 65,536줄까지라 넘으면 머리글을 다시 쓴 다음 시트로 이어 간다.
 */
@Component
class IssueExcelExporter(private val messages: MessageSource, private val entityManager: EntityManager) {

    /** 한 시트에 담는 줄 수이다. 기본은 xls 형식의 한도이다. */
    internal var rowsPerSheet = 65_536

    /** [issues]를 엑셀 파일의 바이트로 만든다. */
    @Transactional(readOnly = true)
    fun export(issues: List<Issue>): ByteArray {
        val output = ByteArrayOutputStream()
        // 쓰는 동안의 중간 결과는 임시 파일에 두어 큰 프로젝트에서 메모리를 덜 쓴다
        val workbook = Workbook.createWorkbook(output, jxl.WorkbookSettings().apply { useTemporaryFileDuringWrite = true })
        val header = headerFormat()
        val body = bodyFormat()
        val date = dateFormat()

        val titles = listOf(
            "No", message("issue.state"), message("title"), message("issue.assignee"), message("issue.content"), message("issue.label"),
            message("issue.createdDate"), message("issue.dueDate"), message("milestone"), "URL", message("common.comment"),
            message("common.comment.author"), message("common.comment.created")
        )
        fun newSheet(): jxl.write.WritableSheet {
            val index = workbook.numberOfSheets
            val sheet = workbook.createSheet(todayMillis().toString() + if (index == 0) "" else " (${index + 1})", index)
            titles.forEachIndexed { column, title ->
                sheet.addCell(Label(column, 0, title, header))
                sheet.setColumnView(column, COLUMN_WIDTH)
            }
            return sheet
        }
        var sheet = newSheet()

        // 예전에 REST로 가져온 이슈에는 시각이 없을 수 있다(R-131). 없으면 칸을 비운다
        fun time(column: Int, row: Int, value: java.util.Date?) { sheet.addCell(if (value == null) Label(column, row, "", body) else jxl.write.DateTime(column, row, value, date)) }

        var line = 0
        fun nextLine() {
            line++
            if (line >= rowsPerSheet) { sheet = newSheet(); line = 1 }
        }
        // 댓글은 이슈를 나누어 그때그때 읽는다
        for (chunk in issues.chunked(1000)) {
            val commentsByIssue = comments(chunk.mapNotNull { it.id })
            for (issue in chunk) {
                nextLine()
                val comments = commentsByIssue[issue.id].orEmpty()
                var column = 0
                fun text(value: String?) { sheet.addCell(Label(column++, line, value.orEmpty(), body)) }
                text(issue.number.toString())
                text(issue.state?.name)
                text(issue.title)
                text(issue.assignee?.user?.name)
                text(issue.body)
                text(issue.labels.sortedBy { it.id }.joinToString(", ") { it.name.orEmpty() })
                time(column++, line, issue.createdDate)
                text(issue.dueDate?.let { SimpleDateFormat("yyyy-MM-dd").format(it) })
                text(issue.milestone?.title)
                text("${dev.yona.util.UrlPaths.projectPath(issue.project?.owner, issue.project?.name)}/issue/${issue.number}")
                comments.forEachIndexed { offset, comment ->
                    if (offset > 0) nextLine()
                    sheet.addCell(Label(column, line, comment.contents.orEmpty(), body))
                    sheet.addCell(Label(column + 1, line, comment.authorName.orEmpty(), body))
                    time(column + 2, line, comment.createdDate)
                }
            }
        }

        workbook.write()
        workbook.close()
        return output.toByteArray()
    }

    /** 이슈별 댓글이다. SQL Server는 한 문장의 매개변수가 2,100개를 넘으면 거절하므로 부르는 쪽이 1,000개씩 나누어 준다(A-704). */
    private fun comments(issueIds: List<Long>): Map<Long, List<IssueComment>> =
        if (issueIds.isEmpty()) emptyMap() else entityManager.createQuery(
            "select c from IssueComment c where c.issue.id in :ids order by c.createdDate, c.id", IssueComment::class.java
        ).setParameter("ids", issueIds).resultList.groupBy { requireNotNull(it.issue?.id) }

    private fun message(key: String): String = messages.getMessage(key, null, key, LocaleContextHolder.getLocale()) ?: key

    /** 오늘 0시의 시각(밀리초)이다. v1.6은 이 값을 시트 이름으로 쓴다. */
    private fun todayMillis(): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun font(size: Int, bold: Boolean) =
        WritableFont(WritableFont.ARIAL, size, if (bold) WritableFont.BOLD else WritableFont.NO_BOLD, false, UnderlineStyle.NO_UNDERLINE, Colour.BLACK, ScriptStyle.NORMAL_SCRIPT)

    private fun headerFormat() = WritableCellFormat(font(14, true)).apply {
        setBorder(Border.ALL, BorderLineStyle.THIN)
        setAlignment(Alignment.CENTRE)
    }

    private fun bodyFormat() = WritableCellFormat(font(12, false)).apply {
        setBorder(Border.NONE, BorderLineStyle.THIN)
        setVerticalAlignment(VerticalAlignment.TOP)
    }

    private fun dateFormat() = WritableCellFormat(DateFormat("yyyy-MM-dd HH:mm")).apply {
        setFont(font(12, false))
        setShrinkToFit(true)
        setAlignment(Alignment.CENTRE)
        setVerticalAlignment(VerticalAlignment.TOP)
    }

    private companion object {
        const val COLUMN_WIDTH = 20
    }
}

package dev.yona.config

import org.hibernate.dialect.sql.ast.SQLServerSqlAstTranslator
import org.hibernate.engine.spi.SessionFactoryImplementor
import org.hibernate.sql.ast.tree.Statement
import org.hibernate.sql.ast.tree.predicate.LikePredicate
import org.hibernate.sql.exec.spi.JdbcOperation

/**
 * MSSQL용 SQL 번역기이다. 기본 [SQLServerSqlAstTranslator]에 하나를 보탠다: 이스케이프 문자를 선언한 `like`의 패턴에서 `[`를 글자 그대로 찾는다.
 *
 * MSSQL의 `like`는 `[공지]`를 "공이나 지 중 한 글자"로 읽는다. 다른 데이터베이스에는 이 문법이 없고, H2처럼 `%`와 `_`가 아닌 글자를 이스케이프하면 오류를 내는 것도 있어
 * [dev.yona.util.LikeEscape]에서 함께 처리할 수 없다. 그래서 `like 패턴 escape '\'`를 `like replace(패턴, '[', '\' + '[') escape '\'`로 그린다. 이스케이프 문자가 없는 `like`는 그대로 둔다.
 */
class YonaSqlServerSqlAstTranslator<T : JdbcOperation>(sessionFactory: SessionFactoryImplementor, statement: Statement) : SQLServerSqlAstTranslator<T>(sessionFactory, statement) {

    override fun renderLikePredicate(likePredicate: LikePredicate) {
        val escape = likePredicate.escapeCharacter ?: return super.renderLikePredicate(likePredicate)
        appendSql("replace(")
        likePredicate.pattern.accept(this)
        appendSql(",'[',")
        escape.accept(this)
        appendSql("+'[')")
        renderEscapeCharacter(escape)
    }
}

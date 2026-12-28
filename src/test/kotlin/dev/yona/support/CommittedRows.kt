package dev.yona.support

import jakarta.persistence.EntityManagerFactory
import org.hibernate.engine.spi.SessionFactoryImplementor
import org.hibernate.persister.collection.AbstractCollectionPersister
import org.hibernate.persister.entity.AbstractEntityPersister
import org.hibernate.type.EntityType
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import javax.sql.DataSource

/**
 * 커밋이 필요한 시험이 만든 행을 시험 뒤에 지우는 도우미이다. 통합 시험은 데이터베이스를 함께 쓰므로 커밋한 행이 남으면 전체를 세거나 `findAll`로 고르는 다른 시험의 결과가 실행 순서에 따라
 * 달라진다. 만들 때 모든 엔티티 표의 가장 큰 번호를 기억하고, [deleteNew]가 그보다 번호가 큰 행과 그 행을 가리키는 연결 표의 행을 지운다.
 *
 * 다음은 지우지 않는다: 번호가 숫자가 아닌 표의 행, 이미 있던 행을 고친 것, 앞의 행과 이어지는 감사 기록(`audit_`으로 시작하는 표).
 */
class CommittedRows(dataSource: DataSource, entityManagerFactory: EntityManagerFactory) {

    /** [table]의 [column]이 [parent] 표의 번호를 가리킨다. */
    private class Reference(val table: String, val column: String, val parent: String)

    private val jdbc = JdbcTemplate(dataSource)
    /** 표의 번호 열과 만들 때의 가장 큰 번호이다. */
    private val last: Map<String, Pair<String, Long>>
    private val joins: List<Reference>
    private val selfs: List<Reference>

    init {
        val factory = entityManagerFactory.unwrap(SessionFactoryImplementor::class.java)
        val entities = mutableListOf<AbstractEntityPersister>(); val collections = mutableListOf<AbstractCollectionPersister>()
        factory.mappingMetamodel.forEachEntityDescriptor { entities += it as AbstractEntityPersister }
        factory.mappingMetamodel.forEachCollectionDescriptor { collections += it as AbstractCollectionPersister }
        last = entities.filter { it.identifierType.returnedClass == java.lang.Long::class.java || it.identifierType.returnedClass == Long::class.java }
            .filter { !it.tableName.lowercase().startsWith("audit_") }.distinctBy { it.tableName }
            .associate { it.tableName to (it.identifierColumnNames.single() to jdbc.queryForObject("select coalesce(max(${it.identifierColumnNames.single()}), 0) from ${it.tableName}", Long::class.java)!!) }
        fun target(type: Any) = ((type as? EntityType)?.getAssociatedEntityName(factory))?.let { (factory.mappingMetamodel.getEntityDescriptor(it) as AbstractEntityPersister).tableName }
        joins = collections.filter { !it.isOneToMany }.flatMap { join ->
            listOfNotNull(
                Reference(join.tableName, join.keyColumnNames.single(), (join.ownerEntityPersister as AbstractEntityPersister).tableName),
                target(join.elementType)?.let { Reference(join.tableName, join.elementColumnNames.single(), it) }
            )
        }
        selfs = entities.flatMap { entity ->
            entity.propertyTypes.indices.filter { target(entity.propertyTypes[it]) == entity.tableName }.map { Reference(entity.tableName, entity.getPropertyColumnNames(it).single(), entity.tableName) }
        }
    }

    /** 만든 뒤에 생긴 행을 모두 지운다. 트랜잭션 밖에서 부른다. 외래 키 때문에 아직 지울 수 없는 표는 가리키는 행을 지운 뒤에 다시 지운다. */
    fun deleteNew() {
        for (join in joins) last[join.parent]?.let { (_, max) -> jdbc.update("delete from ${join.table} where ${join.column} > ?", max) }
        // 원본을 가리키는 포크처럼 같은 표의 행끼리 가리키면 한꺼번에 지울 때 막히므로 먼저 연결을 끊는다
        for (self in selfs) last[self.parent]?.let { (id, max) -> jdbc.update("update ${self.table} set ${self.column} = null where $id > ?", max) }
        var left = last.toList()
        while (left.isNotEmpty()) {
            var failure: DataAccessException? = null
            val blocked = left.filter { (table, key) -> try { jdbc.update("delete from $table where ${key.first} > ?", key.second); false } catch (e: DataAccessException) { failure = e; true } }
            if (blocked.size == left.size) throw checkNotNull(failure)
            left = blocked
        }
    }
}

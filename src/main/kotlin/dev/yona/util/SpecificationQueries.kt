package dev.yona.util

import org.springframework.data.domain.Sort
import org.springframework.data.jpa.domain.Specification
import org.springframework.data.jpa.repository.JpaSpecificationExecutor

/**
 * [specification]에 맞는 행을 [sort] 순서로 앞에서부터 [limit]건까지 조회한다. 전체 개수가 필요 없을 때 쓴다. 쪽(`Page`)으로 조회하면 결과가 [limit]건을 채울 때마다 같은 조건의 전체 개수를 한 번 더 센다.
 */
fun <T : Any> JpaSpecificationExecutor<T>.findFirst(specification: Specification<T>, sort: Sort, limit: Int): List<T> =
    findBy<T, List<T>>(specification) { it.sortBy(sort).limit(limit).all() }

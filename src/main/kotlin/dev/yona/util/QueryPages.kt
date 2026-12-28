package dev.yona.util

import jakarta.persistence.TypedQuery

/**
 * 질의 결과의 한 쪽을 읽는다. 쪽 번호는 주소에서 받은 값이라 아주 클 수 있는데, 정수로 곱하면 넘쳐서 음수 위치가 되어 오류가 난다. 데이터베이스가 받을 수 있는 위치를 넘으면 빈 쪽이다.
 *
 * @param index 0부터 시작하는 쪽 번호. 음수이면 첫 쪽이다
 * @param size 한 쪽의 크기. 1보다 작으면 1이다
 */
fun <T> TypedQuery<T>.page(index: Int, size: Int): List<T> {
    val limit = size.coerceAtLeast(1)
    val first = index.coerceAtLeast(0).toLong() * limit
    return if (first > Int.MAX_VALUE) emptyList() else setFirstResult(first.toInt()).setMaxResults(limit).resultList
}

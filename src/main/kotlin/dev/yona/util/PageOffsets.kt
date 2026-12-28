package dev.yona.util

/** 쪽 번호로 조회의 시작 위치를 구한다. 주소로 받은 쪽 번호에는 상한이 없어 `Int`로 곱하면 음수가 될 수 있다. */
object PageOffsets {

    /**
     * 0부터 세는 [pageIndex] 쪽의 시작 위치이다. `Int`의 범위를 넘으면 그 안에서 가장 뒤인 위치로 자르므로 빈 쪽이 된다. 데이터베이스가 끝 위치를 더해도 넘치지 않게
     * 한 쪽의 개수([size])만큼 남긴다.
     */
    fun of(pageIndex: Int, size: Int): Int = (pageIndex.coerceAtLeast(0).toLong() * size).coerceAtMost((Int.MAX_VALUE - size).toLong()).toInt()

    /** `PageRequest`에 넘길 쪽 번호이다. 시작 위치가 `Int`의 범위를 넘지 않는 마지막 쪽으로 자른다. */
    fun index(pageIndex: Int, size: Int): Int = pageIndex.coerceIn(0, (Int.MAX_VALUE - size) / size)
}

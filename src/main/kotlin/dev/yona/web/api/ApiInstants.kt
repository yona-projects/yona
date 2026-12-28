package dev.yona.web.api

import java.text.ParseException
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import java.util.Date
import java.util.Locale

/**
 * 외부 REST가 기간 조건(`createdSince`, `since`, `until` 등, Magpie 연동 X-23)을 읽는 방법이다. 시간대가 없는 값은 UTC로 본다(서버의 시간대에 따라 결과가 달라지지 않게 한다).
 * `2026-02-01`은 UTC 0시이고, `2026-02-01T09:00:00`은 UTC, `2026-02-01T09:00:00Z`와 `2026-02-01T18:00:00+09:00`은 그대로 받는다. 읽을 수 없으면 `null`이다.
 * 이 API의 응답이 쓰는 콜론 없는 시간대(`2026-02-01T18:00:00+0900`)도 받는다.
 */
object ApiInstants {

    fun parse(text: String?): Date? {
        val value = text?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return try {
            when {
                value.length <= 10 -> Date.from(LocalDate.parse(value).atStartOfDay(ZoneOffset.UTC).toInstant())
                value.endsWith("Z", ignoreCase = true) || ZONE.containsMatchIn(value) -> Date.from(OffsetDateTime.parse(withZoneColon(value)).toInstant())
                else -> Date.from(LocalDateTime.parse(value).toInstant(ZoneOffset.UTC))
            }
        } catch (e: DateTimeParseException) {
            null
        } catch (e: IllegalArgumentException) {
            null // `Date`가 나타낼 수 없는 먼 연도이다
        }
    }

    /**
     * 가져오기(이슈, 게시글, 댓글, 프로젝트)가 받는 시각이다. v1.6 형식(`2026-10-30 AM 10:15:30 +0900`, 영어)을 먼저 읽고, 읽을 수 없으면 [parse]의 ISO-8601을 읽는다(D-83).
     * 없거나 둘 다 읽을 수 없으면 `null`이고, 저장하는 쪽이 만든 시각은 지금으로, 고친 시각은 만든 시각으로 채운다.
     */
    fun parseImported(text: String?): Date? {
        val value = text ?: return null
        return try { SimpleDateFormat("yyyy-MM-dd a hh:mm:ss Z", Locale.ENGLISH).parse(value) } catch (e: ParseException) { parse(value) }
    }

    /** 끝의 시간대가 `+0900`처럼 콜론 없이 적혀 있으면 [OffsetDateTime]이 읽는 `+09:00`으로 바꾼다. */
    internal fun withZoneColon(value: String): String = BARE_ZONE.replace(value, "$1:$2")

    private val ZONE = Regex("[+-]\\d{2}:?\\d{2}$")
    private val BARE_ZONE = Regex("(T.*[+-]\\d{2})(\\d{2})$")

    /** 응답에 쓰는 표기이다(`2026-02-01T09:00:00Z`, 초 단위). */
    fun format(date: Date?): String? = date?.toInstant()?.let { Instant.ofEpochSecond(it.epochSecond).toString() }
}

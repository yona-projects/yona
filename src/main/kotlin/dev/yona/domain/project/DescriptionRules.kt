package dev.yona.domain.project

/** 프로젝트와 조직의 설명 규칙이다. v1.6은 길이를 확인하지 않아 열보다 긴 설명을 보내면 저장에서 실패해 500이었다. */
object DescriptionRules {

    /** 설명 열(`project.overview`, `organization.descr`)의 길이이다. */
    const val MAX_LENGTH = 255

    /** 설명이 너무 길 때 사용자에게 보여 줄 메시지 키이다. */
    const val TOO_LONG = "project.description.tooLong"

    /** 설명이 [MAX_LENGTH]자를 넘으면 `true`이다. */
    fun isTooLong(description: String?): Boolean = (description?.length ?: 0) > MAX_LENGTH
}

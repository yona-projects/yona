package dev.yona.support

import java.io.File

/**
 * 소스를 훑어 금지한 표현을 찾는 시험이 함께 쓰는 파일 목록이다. 폴더 이름이 바뀌어 빈 목록을 검사하고 통과하는 일이 없도록, 폴더마다 파일이 하나 이상인지 확인한다.
 */
object AppSources {

    /** 정적 자원의 스크립트 폴더이다. */
    val javascripts = File("src/main/resources/static/assets/javascripts")

    /** 새 UI 스크립트의 TypeScript 원본 폴더이다(D-139). */
    val typescript = File("src/main/frontend/ts")

    /** 화면 템플릿 폴더이다. */
    val templates = File("src/main/resources/templates")

    /** 직접 쓴 화면 스크립트이다. `common`과 `esm`의 JS, TypeScript 원본을 하위 폴더까지 담는다. 벤더 파일(`lib`)과 번들은 없다. */
    fun scripts(): List<File> = files(File(javascripts, "common"), "js") + files(File(javascripts, "esm"), "js") + files(typescript, "ts")

    /** 모든 HTML 템플릿이다. */
    fun templateFiles(): List<File> = files(templates, "html")

    /** [root] 아래에서 확장자가 [extension]인 파일이다. 하나도 없으면 예외를 던진다. */
    fun files(root: File, extension: String): List<File> {
        val found = root.walkTopDown().filter { it.isFile && it.extension == extension }.toList()
        check(found.isNotEmpty()) { "$root 에 .$extension 파일이 없다. 훑을 폴더가 바뀌었는지 확인한다" }
        return found
    }
}

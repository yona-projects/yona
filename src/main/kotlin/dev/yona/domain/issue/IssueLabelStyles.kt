package dev.yona.domain.issue

/**
 * 라벨 색을 CSS로 바꾼다. v1.6 `app/views/common/issueLabelColor.scala.html`에 해당한다.
 *
 * 글자색은 배경색의 밝기(`R*0.21 + G*0.72 + B*0.07`)가 192를 넘으면 `dimgray`, 아니면 `white`이다.
 * 색은 `rgb(r,g,b)`(백분율과 투명도, 공백 구분도 읽는다), 16진수(`#` 생략 가능), CSS의 색 이름을 읽는다. 투명도는 밝기에 넣지 않는다. 읽을 수 없는 색은 흰색으로 본다.
 * 저장된 값은 바꾸지 않고 화면에 쓸 때만 CSS가 읽는 모양으로 바꾼다.
 *
 * 3자리 16진수(`#abc`)는 글자마다 두 번씩 써서 `#aabbcc`로 읽는다. v1.6은 문자열 전체를 두 번 반복해 길이가 맞지 않아 흰색으로 처리했다
 * ([refactoring-backlog.md] R-22, 고쳤다).
 */
object IssueLabelStyles {

    private const val DARK_THRESHOLD = 192
    /** 라벨의 색으로 받는 형식이다: 16진수(`#` 생략 가능), `rgb()`와 `rgba()`, CSS의 색 이름. */
    private val COLOR = Regex("#?[0-9a-fA-F]{3}|#?[0-9a-fA-F]{6}|#?[0-9a-fA-F]{8}|rgba?\\([0-9.,% ]{1,40}\\)|[a-zA-Z]{1,30}")
    private const val DEFAULT_COLOR = "#ffffff"
    /** `#` 없는 16진수이다. 이 모양의 CSS 색 이름은 없다. */
    private val BARE_HEX = Regex("[0-9a-fA-F]{3}|[0-9a-fA-F]{6}|[0-9a-fA-F]{8}")
    private val HEX = Regex("#(?:[0-9a-f]{3}|[0-9a-f]{6}|[0-9a-f]{8})")

    /** [color]를 라벨의 색으로 저장할 수 있으면 `true`이다. 색은 스타일 시트와 `style` 속성에 그대로 쓰이므로 다른 선언이나 주소를 담은 값은 받지 않는다. */
    fun isColor(color: String): Boolean = COLOR.matches(color)

    /** 화면에 쓸 색이다. `#` 없는 16진수는 CSS가 색으로 읽지 않으므로 `#`을 붙이고, 검사하기 전에 저장된 값이 색이 아니면 흰색으로 바꾼다. */
    fun safeColor(color: String?): String = color?.trim()?.takeIf(::isColor)?.let { if (BARE_HEX.matches(it)) "#$it" else it } ?: DEFAULT_COLOR

    /** 라벨 목록의 스타일 시트 본문이다. */
    fun css(labels: List<IssueLabel>): String = buildString {
        for (label in labels) {
            val color = safeColor(label.color)
            append(".issue-label[data-label-id=\"${label.id}\"]{\n")
            append("    box-shadow: inset 2px 0 0px $color;\n")
            append("    -webkit-box-shadow: inset 2px 0 0px $color;\n")
            append("    -moz-box-shadow: inset 2px 0 0px $color;\n")
            append("}\n")
            append(".issue-label.active[data-label-id=\"${label.id}\"]{\n")
            append("    background-color: $color;\n")
            append("    color: ${textColor(label.color.orEmpty())};\n")
            append("}\n")
        }
    }

    /** 배경색 [background] 위에 쓸 글자색이다. */
    fun textColor(background: String): String {
        val rgb = parse(safeColor(background).lowercase())
        val brightness = rgb[0] * 0.21 + rgb[1] * 0.72 + rgb[2] * 0.07
        return if (brightness > DARK_THRESHOLD) "dimgray" else "white"
    }

    /** [safeColor]를 지난 소문자 색의 빨강, 초록, 파랑이다. */
    private fun parse(color: String): DoubleArray = when {
        color.startsWith("rgb") -> parseRgb(color)
        HEX.matches(color) -> parseHex(color.drop(1))
        else -> NAMES[color]?.let(::parseHex)
    } ?: doubleArrayOf(255.0, 255.0, 255.0)

    private fun parseRgb(color: String): DoubleArray? {
        val parts = color.substringAfter('(').substringBefore(')').split(',', ' ').filter { it.isNotEmpty() }.take(3)
            .map { part -> if (part.endsWith("%")) part.dropLast(1).toDoubleOrNull()?.times(2.55) else part.toDoubleOrNull() }
        return parts.filterNotNull().takeIf { it.size == 3 }?.toDoubleArray()
    }

    /** `#`을 뗀 3, 6, 8자리 16진수를 읽는다. v1.6은 3자리 색을 문자열 전체를 반복해 늘려 6자리가 되지 못했다(R-22). 8자리의 끝 두 자리는 투명도이다. */
    private fun parseHex(digits: String): DoubleArray {
        val full = if (digits.length == 3) digits.map { "$it$it" }.joinToString("") else digits
        return DoubleArray(3) { full.substring(it * 2, it * 2 + 2).toInt(16).toDouble() }
    }

    /** CSS의 색 이름과 16진수이다(CSS Color Module Level 4의 148개). */
    private val NAMES: Map<String, String> = """
        aliceblue f0f8ff antiquewhite faebd7 aqua 00ffff aquamarine 7fffd4 azure f0ffff beige f5f5dc bisque ffe4c4 black 000000
        blanchedalmond ffebcd blue 0000ff blueviolet 8a2be2 brown a52a2a burlywood deb887 cadetblue 5f9ea0 chartreuse 7fff00 chocolate d2691e
        coral ff7f50 cornflowerblue 6495ed cornsilk fff8dc crimson dc143c cyan 00ffff darkblue 00008b darkcyan 008b8b darkgoldenrod b8860b
        darkgray a9a9a9 darkgreen 006400 darkgrey a9a9a9 darkkhaki bdb76b darkmagenta 8b008b darkolivegreen 556b2f darkorange ff8c00 darkorchid 9932cc
        darkred 8b0000 darksalmon e9967a darkseagreen 8fbc8f darkslateblue 483d8b darkslategray 2f4f4f darkslategrey 2f4f4f darkturquoise 00ced1 darkviolet 9400d3
        deeppink ff1493 deepskyblue 00bfff dimgray 696969 dimgrey 696969 dodgerblue 1e90ff firebrick b22222 floralwhite fffaf0 forestgreen 228b22
        fuchsia ff00ff gainsboro dcdcdc ghostwhite f8f8ff gold ffd700 goldenrod daa520 gray 808080 green 008000 greenyellow adff2f
        grey 808080 honeydew f0fff0 hotpink ff69b4 indianred cd5c5c indigo 4b0082 ivory fffff0 khaki f0e68c lavender e6e6fa
        lavenderblush fff0f5 lawngreen 7cfc00 lemonchiffon fffacd lightblue add8e6 lightcoral f08080 lightcyan e0ffff lightgoldenrodyellow fafad2 lightgray d3d3d3
        lightgreen 90ee90 lightgrey d3d3d3 lightpink ffb6c1 lightsalmon ffa07a lightseagreen 20b2aa lightskyblue 87cefa lightslategray 778899 lightslategrey 778899
        lightsteelblue b0c4de lightyellow ffffe0 lime 00ff00 limegreen 32cd32 linen faf0e6 magenta ff00ff maroon 800000 mediumaquamarine 66cdaa
        mediumblue 0000cd mediumorchid ba55d3 mediumpurple 9370db mediumseagreen 3cb371 mediumslateblue 7b68ee mediumspringgreen 00fa9a mediumturquoise 48d1cc mediumvioletred c71585
        midnightblue 191970 mintcream f5fffa mistyrose ffe4e1 moccasin ffe4b5 navajowhite ffdead navy 000080 oldlace fdf5e6 olive 808000
        olivedrab 6b8e23 orange ffa500 orangered ff4500 orchid da70d6 palegoldenrod eee8aa palegreen 98fb98 paleturquoise afeeee palevioletred db7093
        papayawhip ffefd5 peachpuff ffdab9 peru cd853f pink ffc0cb plum dda0dd powderblue b0e0e6 purple 800080 rebeccapurple 663399
        red ff0000 rosybrown bc8f8f royalblue 4169e1 saddlebrown 8b4513 salmon fa8072 sandybrown f4a460 seagreen 2e8b57 seashell fff5ee
        sienna a0522d silver c0c0c0 skyblue 87ceeb slateblue 6a5acd slategray 708090 slategrey 708090 snow fffafa springgreen 00ff7f
        steelblue 4682b4 tan d2b48c teal 008080 thistle d8bfd8 tomato ff6347 turquoise 40e0d0 violet ee82ee wheat f5deb3
        white ffffff whitesmoke f5f5f5 yellow ffff00 yellowgreen 9acd32
    """.trim().split(Regex("\\s+")).chunked(2).associate { (name, hex) -> name to hex }
}

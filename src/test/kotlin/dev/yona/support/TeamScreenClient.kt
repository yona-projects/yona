package dev.yona.support

import dev.yona.domain.user.User
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import java.net.URI

/** 팀 화면의 시험이 브라우저처럼 화면을 열고 폼을 보내게 한다. 사용자마다 로그인한 세션을 하나씩 쓴다. */
class TeamScreenClient(private val mockMvc: MockMvc) {
    private val sessions = HashMap<Long, MockHttpSession>()

    private fun session(user: User) = sessions.getOrPut(user.id!!) {
        MockHttpSession().also { mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", TeamTestSupport.PASSWORD)) }
    }

    fun open(user: User?, path: String): MockHttpServletResponse = mockMvc.perform(get(URI.create(encode(path))).also { if (user != null) it.session(session(user)) }).andReturn().response

    /** [user]로 로그인해 DELETE 요청을 보낸다. */
    fun delete(user: User, path: String): MockHttpServletResponse = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(URI.create(encode(path))).session(session(user))).andReturn().response

    /** [user]에게 보이는 JSON이다. */
    fun json(user: User, path: String): String = mockMvc.perform(get(URI.create(encode(path))).session(session(user)).accept("application/json")).andReturn().response.also { it.characterEncoding = "UTF-8" }.contentAsString

    /** [user]가 JSON을 달라고 했을 때의 응답이다. */
    fun jsonResponse(user: User, path: String): MockHttpServletResponse = mockMvc.perform(get(URI.create(encode(path))).session(session(user)).accept("application/json")).andReturn().response

    /** [jsonResponse]의 상태 코드이다. */
    fun jsonStatus(user: User, path: String): Int = jsonResponse(user, path).status

    fun page(user: User, path: String): Document = Jsoup.parse(open(user, path).contentAsString)

    fun send(user: User, path: String, vararg form: Pair<String, String>): MockHttpServletResponse =
        mockMvc.perform(post(URI.create(encode(path))).session(session(user)).also { request -> form.forEach { (name, value) -> request.param(name, value) } }).andReturn().response

    private fun encode(path: String) = URI(null, null, path.substringBefore('?'), path.substringAfter('?', "").ifEmpty { null }, null).toASCIIString()
}

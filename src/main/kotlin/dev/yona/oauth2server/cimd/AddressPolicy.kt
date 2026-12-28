package dev.yona.oauth2server.cimd

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/**
 * CIMD 문서와 원격 저장소를 가져오거나 웹훅을 보낼 때 연결해도 되는 주소를 가른다(추가 개발 항목 X-1, `decisions.md` D-71, IETF 초안 8.6절). 특수 용도 주소(RFC 6890: 루프백, 사설, 링크 로컬, 공유 주소 공간, 문서용, 예약,
 * 멀티캐스트 등)로 풀리는 이름은 가져오지 않는다. 이것이 서버가 내부 자원을 대신 읽게 하는 공격(SSRF)을 막는 핵심이다. IPv4 매핑과 NAT64 IPv6 주소는 안쪽 IPv4 주소로 판정한다.
 */
object AddressPolicy {

    /** [address]가 인터넷에서 라우팅되는 공인 주소이면 `true`이다. */
    fun isPublic(address: InetAddress): Boolean = when (address) {
        is Inet4Address -> publicV4(address.address)
        is Inet6Address -> publicV6(address.address)
        else -> false
    }

    /**
     * 서버 이름이나 숫자 주소인 [host]를 풀어 나온 주소가 모두 공인 주소이면 `true`이다. 풀 수 없는 이름은 연결할 때 실패하므로 `true`이다. 이름의 답은 바뀔 수 있으므로 주소를 받아
     * 둘 때의 안내에만 쓰고, 막아야 하면 연결할 때 다시 본다.
     */
    fun isPublicHost(host: String): Boolean {
        val addresses = runCatching { InetAddress.getAllByName(host).toList() }.getOrNull() ?: return true
        return addresses.all { isPublic(it) }
    }

    private fun u(b: Byte) = b.toInt() and 0xFF

    private fun publicV4(a: ByteArray): Boolean {
        val b0 = u(a[0]); val b1 = u(a[1]); val b2 = u(a[2])
        return !(
            b0 == 0 || b0 == 10 || b0 == 127 || b0 >= 224 ||
                (b0 == 100 && b1 in 64..127) || (b0 == 169 && b1 == 254) || (b0 == 172 && b1 in 16..31) || (b0 == 192 && b1 == 168) ||
                (b0 == 192 && b1 == 0 && (b2 == 0 || b2 == 2)) || (b0 == 192 && b1 == 88 && b2 == 99) || (b0 == 198 && b1 in 18..19) ||
                (b0 == 198 && b1 == 51 && b2 == 100) || (b0 == 203 && b1 == 0 && b2 == 113)
            )
    }

    /**
     * 인터넷에 할당된 유니캐스트 대역(2000::/3)만 공인으로 보고 그 안의 특수 용도 대역을 뺀다. 막을 대역을 하나씩 적으면 새로 정해지거나 빠뜨린 대역(로컬 NAT64 `64:ff9b:1::/48`, IPv4 호환 `::/96`, 폐기 전용 `100::/64` 등)이 열린다.
     */
    private fun publicV6(a: ByteArray): Boolean {
        // IPv4 매핑(::ffff:a.b.c.d)과 NAT64(64:ff9b::/96)는 안쪽 IPv4 주소로 판정한다
        if (a.take(10).all { it.toInt() == 0 } && u(a[10]) == 0xFF && u(a[11]) == 0xFF) return publicV4(a.copyOfRange(12, 16))
        if (u(a[0]) == 0x00 && u(a[1]) == 0x64 && u(a[2]) == 0xFF && u(a[3]) == 0x9B && a.slice(4..11).all { it.toInt() == 0 }) return publicV4(a.copyOfRange(12, 16))
        val b0 = u(a[0]); val b1 = u(a[1]); val b2 = u(a[2]); val b3 = u(a[3])
        if ((b0 and 0xE0) != 0x20) return false
        return !(
            (b0 == 0x20 && b1 == 0x01 && b2 < 0x02) || // 2001::/23 프로토콜 할당(Teredo 2001::/32 포함)
                (b0 == 0x20 && b1 == 0x01 && b2 == 0x0D && b3 == 0xB8) || // 2001:db8::/32 문서용
                (b0 == 0x20 && b1 == 0x02) || // 2002::/16 6to4(안쪽 IPv4로 이어진다)
                (b0 == 0x3F && b1 == 0xFF && b2 < 0x10) // 3fff::/20 문서용
            )
    }
}

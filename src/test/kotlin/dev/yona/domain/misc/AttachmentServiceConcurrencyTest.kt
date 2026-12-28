package dev.yona.domain.misc

import dev.yona.domain.enumeration.ResourceType
import dev.yona.support.AbstractIntegrationTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.io.File
import kotlin.concurrent.thread
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 같은 내용의 파일을 올리는 요청과 지우는 요청이 겹칠 때를 바깥 트랜잭션 없이 검증한다. 만든 첨부는 시험이 끝나면 지운다. */
@TestPropertySource(properties = ["yona.data-dir=build/tmp/it-attachments-concurrency"])
class AttachmentServiceConcurrencyTest : AbstractIntegrationTest() {

    @Autowired private lateinit var service: AttachmentService
    @Autowired private lateinit var attachments: AttachmentRepository
    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    private val owner = "atc${System.nanoTime()}"
    private val container = 987_600_000L

    @AfterEach
    fun clean() {
        attachments.deleteAll(attachments.findAll().filter { it.ownerLoginId == owner })
        File("build/tmp/it-attachments-concurrency").deleteRecursively()
    }

    private fun store(name: String) = service.store("같은 내용 $owner".byteInputStream(), name, ResourceType.PROJECT, container, owner).attachment

    @Test
    fun `같은 내용을 올리는 트랜잭션이 끝나기 전에 마지막 첨부를 지워도 파일이 남는다`() {
        val old = store("old.txt")
        lateinit var added: Attachment
        TransactionTemplate(transactionManager).executeWithoutResult {
            added = store("new.txt")
            // 아직 커밋하지 않은 새 첨부는 지우는 쪽에서 보이지 않는다
            thread { service.delete(old) }.join()
        }
        assertTrue(service.fileOf(added).isFile, "새 첨부의 파일이 남아 있어야 한다")
        service.delete(added)
        assertFalse(service.fileOf(added).exists(), "올리는 요청이 끝난 뒤 마지막 첨부를 지우면 파일도 지운다")
    }
}

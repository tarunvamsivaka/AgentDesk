package com.agentdesk.tools.impl

import com.agentdesk.core.persistence.dao.ExpenseEntryDao
import com.agentdesk.core.persistence.entity.ExpenseEntryEntity
import com.agentdesk.core.security.Redactor
import com.agentdesk.knowledge.ledger.ReceiptBillParser
import com.agentdesk.tools.executor.ToolRequest
import com.agentdesk.tools.executor.ToolResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ReceiptLedgerToolTest {

    private lateinit var fakeDao: FakeExpenseEntryDao
    private lateinit var tool: ReceiptLedgerTool

    @Before
    fun setUp() {
        fakeDao = FakeExpenseEntryDao()
        tool = ReceiptLedgerTool(
            parser = ReceiptBillParser(),
            expenseEntryDao = fakeDao,
            redactor = Redactor()
        )
    }

    @Test
    fun `returns error when no receipt text is provided`() = runTest {
        val result = tool.execute(ToolRequest(toolId = "parse_receipt", parameters = emptyMap()))
        assertTrue(result is ToolResult.Error)
        assertEquals(0, fakeDao.count())
    }

    @Test
    fun `parses single receipt with vendor category and due date and persists to dao`() = runTest {
        val result = tool.execute(
            ToolRequest(
                toolId = "parse_receipt",
                parameters = mapOf(
                    "text" to "Airtel broadband bill of Rs 999 due by 05/01/2027"
                )
            )
        )
        assertTrue(result is ToolResult.Success)
        val success = result as ToolResult.Success
        assertTrue(success.message.contains("Airtel"))
        assertTrue(success.message.contains("Rs 999"))
        assertTrue(success.message.contains("Utilities & Bills"))
        assertTrue(success.message.contains("05/01/2027"))

        assertEquals(1, fakeDao.count())
        val persisted = fakeDao.entries.single()
        assertEquals(99_900L, persisted.amountMinorUnits)
        assertEquals("Utilities & Bills", persisted.category)
        assertEquals("05/01/2027", persisted.dueDateText)
    }

    @Test
    fun `summarizes and persists multiple newline-separated expenses`() = runTest {
        val result = tool.execute(
            ToolRequest(
                toolId = "parse_receipt",
                parameters = mapOf(
                    "receipt" to "Paid Rs 250 to Swiggy for lunch\nPaid Rs 150 to Uber for ride"
                )
            )
        )
        assertTrue(result is ToolResult.Success)
        val success = result as ToolResult.Success
        assertTrue(success.message.contains("Rs 400"))
        assertTrue(success.message.contains("2 item(s)"))

        assertEquals(2, fakeDao.count())
        assertEquals(40_000L, fakeDao.entries.sumOf { it.amountMinorUnits })
    }

    @Test
    fun `scrubs PII before persisting receipt snippet to dao`() = runTest {
        val result = tool.execute(
            ToolRequest(
                toolId = "parse_receipt",
                parameters = mapOf(
                    "text" to "Paid Rs 500 to Swiggy receipt sent to alice@example.com"
                )
            )
        )
        assertTrue(result is ToolResult.Success)
        val persisted = fakeDao.entries.single()
        assertFalse(persisted.sourceSnippet.contains("alice@example.com"))
        assertTrue(persisted.sourceSnippet.contains("[EMAIL]"))
    }

    private class FakeExpenseEntryDao : ExpenseEntryDao {
        private var nextId = 1L
        private val flow = MutableStateFlow<List<ExpenseEntryEntity>>(emptyList())
        val entries: List<ExpenseEntryEntity> get() = flow.value

        override suspend fun insert(entry: ExpenseEntryEntity): Long {
            val id = if (entry.id == 0L) nextId++ else entry.id
            flow.value = listOf(entry.copy(id = id)) + flow.value
            return id
        }

        override fun observeRecent(limit: Int): Flow<List<ExpenseEntryEntity>> =
            flow.map { it.take(limit) }

        override suspend fun totalMinorUnitsSince(sinceMillis: Long): Long =
            flow.value.filter { it.capturedAtMillis >= sinceMillis }.sumOf { it.amountMinorUnits }

        override suspend fun count(): Int = flow.value.size

        override suspend fun deleteById(id: Long) {
            flow.value = flow.value.filterNot { it.id == id }
        }

        override suspend fun deleteAll() {
            flow.value = emptyList()
        }
    }
}

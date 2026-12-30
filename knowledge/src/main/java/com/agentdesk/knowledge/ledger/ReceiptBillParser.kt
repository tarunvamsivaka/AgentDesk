package com.agentdesk.knowledge.ledger

import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToLong

/**
 * Deterministic expense categories for offline receipt and bill tracking (Wave 2 AD-016).
 */
enum class ExpenseCategory(val displayName: String) {
    FOOD("Food & Dining"),
    UTILITIES("Utilities & Bills"),
    GROCERIES("Groceries"),
    TRAVEL("Travel & Transport"),
    SHOPPING("Shopping"),
    EDUCATION("Study & Books"),
    OTHER("Other")
}

/**
 * Structured expense record parsed offline from OCR receipt text or payment notifications.
 * Amounts are stored in integer minor units (paise/cents) to eliminate floating-point drift.
 */
data class ParsedExpenseEntry(
    val vendor: String,
    val amountMinorUnits: Long,
    val currency: String = "INR",
    val category: ExpenseCategory,
    val dueDateText: String? = null,
    val recordedAtMillis: Long
)

/**
 * Deterministic SQL-style summary produced without LLM arithmetic.
 */
data class ExpenseLedgerSummary(
    val totalMinorUnits: Long,
    val entryCount: Int,
    val totalsByCategory: Map<ExpenseCategory, Long>,
    val formattedSummary: String
)

/**
 * Zero-LLM, < 5 ms offline receipt, bill, and UPI payment parser (Wave 2 AD-016).
 */
@Singleton
class ReceiptBillParser @Inject constructor() {

    fun parse(
        rawText: String,
        recordedAtMillis: Long = System.currentTimeMillis()
    ): ParsedExpenseEntry? {
        val text = rawText.trim()
        if (text.isBlank()) return null

        val amountMatch = AMOUNT_REGEX.find(text) ?: return null
        val numericText = amountMatch.groupValues[1].replace(",", "")
        val parsedDouble = numericText.toDoubleOrNull() ?: return null
        val minorUnits = (parsedDouble * 100.0).roundToLong()
        if (minorUnits <= 0L) return null

        val category = classifyCategory(text)
        val vendor = extractVendor(text, category)
        val dueDate = DUE_DATE_REGEX.find(text)?.groupValues?.getOrNull(1)?.trim()

        return ParsedExpenseEntry(
            vendor = vendor,
            amountMinorUnits = minorUnits,
            currency = "INR",
            category = category,
            dueDateText = dueDate,
            recordedAtMillis = recordedAtMillis
        )
    }

    fun summarize(entries: List<ParsedExpenseEntry>): ExpenseLedgerSummary {
        if (entries.isEmpty()) {
            return ExpenseLedgerSummary(
                totalMinorUnits = 0L,
                entryCount = 0,
                totalsByCategory = emptyMap(),
                formattedSummary = "No expenses recorded yet."
            )
        }

        val total = entries.sumOf { it.amountMinorUnits }
        val byCategory = entries
            .groupBy { it.category }
            .mapValues { (_, list) -> list.sumOf { it.amountMinorUnits } }
            .toList()
            .sortedByDescending { it.second }
            .toMap()

        val summary = buildString {
            append("Total spent: ${formatInr(total)} across ${entries.size} item(s).\n")
            byCategory.forEach { (category, catTotal) ->
                append("- ${category.displayName}: ${formatInr(catTotal)}\n")
            }
        }.trim()

        return ExpenseLedgerSummary(
            totalMinorUnits = total,
            entryCount = entries.size,
            totalsByCategory = byCategory,
            formattedSummary = summary
        )
    }

    fun formatInr(minorUnits: Long): String {
        val rupees = minorUnits / 100L
        val paise = minorUnits % 100L
        return if (paise == 0L) {
            "Rs $rupees"
        } else {
            "Rs $rupees.${paise.toString().padStart(2, '0')}"
        }
    }

    private fun classifyCategory(text: String): ExpenseCategory {
        val lower = text.lowercase()
        return when {
            UTILITY_KEYWORDS.any { lower.contains(it) } -> ExpenseCategory.UTILITIES
            FOOD_KEYWORDS.any { lower.contains(it) } -> ExpenseCategory.FOOD
            GROCERY_KEYWORDS.any { lower.contains(it) } -> ExpenseCategory.GROCERIES
            TRAVEL_KEYWORDS.any { lower.contains(it) } -> ExpenseCategory.TRAVEL
            EDUCATION_KEYWORDS.any { lower.contains(it) } -> ExpenseCategory.EDUCATION
            SHOPPING_KEYWORDS.any { lower.contains(it) } -> ExpenseCategory.SHOPPING
            else -> ExpenseCategory.OTHER
        }
    }

    private fun extractVendor(text: String, category: ExpenseCategory): String {
        val lower = text.lowercase()
        for ((keyword, label) in KNOWN_VENDORS) {
            if (lower.contains(keyword)) return label
        }
        val paidTo = PAID_TO_REGEX.find(text)?.groupValues?.getOrNull(1)?.trim()
        if (!paidTo.isNullOrBlank()) return paidTo.take(40)
        return category.displayName
    }

    companion object {
        private val AMOUNT_REGEX = Regex(
            pattern = """(?:Rs\.?|INR|₹)\s?(\d{1,3}(?:,\d{2,3})*(?:\.\d{1,2})?|\d+(?:\.\d{1,2})?)""",
            option = RegexOption.IGNORE_CASE
        )

        private val DUE_DATE_REGEX = Regex(
            pattern = """\bdue(?:\s+(?:on|by|date))?\s*[:#-]?\s*([A-Za-z]{3,9}\s+\d{1,2}(?:,\s*\d{4})?|\d{1,2}[/-]\d{1,2}(?:[/-]\d{2,4})?)""",
            option = RegexOption.IGNORE_CASE
        )

        private val PAID_TO_REGEX = Regex(
            pattern = """\b(?:paid\s+to|at|from)\s+([A-Z][A-Za-z0-9 &.-]{2,32})"""
        )

        private val KNOWN_VENDORS = listOf(
            "swiggy" to "Swiggy",
            "zomato" to "Zomato",
            "amazon" to "Amazon",
            "flipkart" to "Flipkart",
            "irctc" to "IRCTC",
            "uber" to "Uber",
            "ola" to "Ola",
            "rapido" to "Rapido",
            "blinkit" to "Blinkit",
            "zepto" to "Zepto",
            "bigbasket" to "BigBasket",
            "dmart" to "DMart",
            "airtel" to "Airtel",
            "jio" to "Jio",
            "electricity" to "Electricity Bill",
            "broadband" to "Broadband Bill"
        )

        private val UTILITY_KEYWORDS = listOf("electricity", "power bill", "water bill", "broadband", "wifi", "recharge", "jio", "airtel", "gas bill", "fastag")
        private val FOOD_KEYWORDS = listOf("swiggy", "zomato", "restaurant", "cafe", "biryani", "pizza", "lunch", "dinner", "breakfast", "canteen", "food")
        private val GROCERY_KEYWORDS = listOf("blinkit", "zepto", "bigbasket", "dmart", "supermarket", "grocery", "groceries", "vegetables", "milk")
        private val TRAVEL_KEYWORDS = listOf("irctc", "train", "bus", "flight", "uber", "ola", "rapido", "metro", "petrol", "fuel", "ticket")
        private val EDUCATION_KEYWORDS = listOf("tuition", "exam fee", "textbook", "book", "course", "college", "stationery", "xerox")
        private val SHOPPING_KEYWORDS = listOf("amazon", "flipkart", "myntra", "meesho", "order", "mall")
    }
}

package com.app.lira.ui.screens.insights

import com.app.lira.data.BankGuess
import java.time.LocalDate
import java.time.YearMonth

/** One column of the month sheet. */
data class SheetColumn(val name: String, val kind: Kind, val total: Double) {
    enum class Kind { Category, Fixed, Other }
}

/** A month laid out like a spreadsheet: days down, categories across. */
data class MonthSheet(
    val month: YearMonth,
    val cameIn: Double,
    val fixed: Double,
    val variable: Double,
    val saved: Double,
    val columns: List<SheetColumn>,
    /** day of month → column name → spent */
    val cells: Map<Int, Map<String, Double>>,
    /** Which column each entry landed in (null for income and savings, which have none). */
    val columnOf: Map<Int, String?>
) {
    val left: Double get() = cameIn - fixed - variable - saved
    fun dayTotal(day: Int): Double = cells[day]?.values?.sum() ?: 0.0

    companion object {
        const val FIXED = "Fixed"
        const val OTHER = "Other"
        private const val MAX_CATEGORIES = 5

        /** [isFixed] says whether a payment's name is a known subscription. */
        fun build(month: YearMonth, entries: List<InsightEntry>, isFixed: (String) -> Boolean): MonthSheet {
            fun isKind(e: InsightEntry, g: BankGuess) = e.categoryName?.let { g.match(listOf(it)) != null } == true
            val spend = entries.filter { it.countsAsSpend }
            val (savings, rest) = spend.partition { isKind(it, BankGuess.Savings) }
            val (fixed, variable) = rest.partition { it.recurringId != null || isKind(it, BankGuess.Bills) || it.description?.let(isFixed) == true }
            val top = variable.filter { it.categoryName != null && !it.categoryName.equals(OTHER, true) }
                .groupBy { it.categoryName!! }.mapValues { (_, l) -> l.sumOf { it.amount } }
                .entries.sortedByDescending { it.value }.take(MAX_CATEGORIES).map { it.key }
            val columnOf = HashMap<Int, String?>()
            fixed.forEach { columnOf[it.id] = FIXED }
            variable.forEach { columnOf[it.id] = it.categoryName?.takeIf { c -> c in top } ?: OTHER }
            val totals = (fixed + variable).groupBy { columnOf.getValue(it.id)!! }.mapValues { (_, l) -> l.sumOf { it.amount } }
            val columns = top.map { SheetColumn(it, SheetColumn.Kind.Category, totals.getValue(it)) } +
                listOfNotNull(
                    totals[FIXED]?.let { SheetColumn(FIXED, SheetColumn.Kind.Fixed, it) },
                    totals[OTHER]?.let { SheetColumn(OTHER, SheetColumn.Kind.Other, it) }
                )
            val cells = (fixed + variable).groupBy { it.date.dayOfMonth }
                .mapValues { (_, l) -> l.groupBy { columnOf.getValue(it.id)!! }.mapValues { (_, x) -> x.sumOf { it.amount } } }
            return MonthSheet(
                month, entries.filter { it.countsAsIncome }.sumOf { it.amount },
                fixed.sumOf { it.amount }, variable.sumOf { it.amount }, savings.sumOf { it.amount }, columns, cells, columnOf
            )
        }

        /** Days that count for an average: the whole month, or up to today. */
        fun daysSoFar(month: YearMonth, today: LocalDate): Int = when {
            month == YearMonth.from(today) -> today.dayOfMonth
            month.isAfter(YearMonth.from(today)) -> 0
            else -> month.lengthOfMonth()
        }
    }
}

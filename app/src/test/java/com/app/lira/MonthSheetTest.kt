package com.app.lira

import com.app.lira.ui.screens.insights.InsightEntry
import com.app.lira.ui.screens.insights.MonthSheet
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

class MonthSheetTest {
    private val month = YearMonth.of(2026, 12)
    private var id = 0
    private fun e(day: Int, amount: Double, cat: String?, name: String? = null, income: Boolean = false, rec: Int? = null) =
        InsightEntry(++id, amount, income, month.atDay(day).atStartOfDay(), cat, name, null, rec, null)

    @Test fun splitsFixedVariableAndSaved() {
        val s = MonthSheet.build(month, listOf(
            e(1, 1000.0, null, income = true), e(1, 200.0, "Savings"), e(3, 30.0, "Bills"), e(4, 20.0, "Fun", "Gym"),
            e(4, 12.0, "Food"), e(5, 9.0, null, rec = 1), e(5, 5.0, null)
        )) { it == "Gym" }
        assertEquals(59.0, s.fixed, 0.001); assertEquals(17.0, s.variable, 0.001); assertEquals(200.0, s.saved, 0.001)
        assertEquals(724.0, s.left, 0.001)
        assertEquals(listOf("Food", "Fixed", "Other"), s.columns.map { it.name })
        assertEquals(0.0, s.dayTotal(1), 0.001)   // income and savings aren't spending
        assertEquals(32.0, s.dayTotal(4), 0.001)
    }

    @Test fun smallCategoriesFoldIntoOther_withoutLosingMoney() {
        val cats = listOf("A", "B", "C", "D", "E", "F", "Other")
        val s = MonthSheet.build(month, cats.mapIndexed { i, c -> e(i + 1, 70.0 - i * 10, c) }) { false }
        assertEquals(listOf("A", "B", "C", "D", "E", "Other"), s.columns.map { it.name })
        assertEquals(s.variable, s.columns.sumOf { it.total }, 0.001)
        assertEquals(s.variable, (1..31).sumOf { s.dayTotal(it) }, 0.001)
    }

    @Test fun averagesStopAtToday() {
        assertEquals(5, MonthSheet.daysSoFar(month, LocalDate.of(2026, 12, 5)))
        assertEquals(31, MonthSheet.daysSoFar(month, LocalDate.of(2027, 1, 5)))
        assertEquals(0, MonthSheet.daysSoFar(month, LocalDate.of(2026, 11, 5)))
    }
}

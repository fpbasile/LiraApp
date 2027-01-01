package com.app.lira.ui.screens.insights

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.navigation.NavHostController
import com.app.lira.data.CategoryLook
import com.app.lira.data.CategoryStyle
import com.app.lira.data.CurrencyPreference
import com.app.lira.data.repository.CategoryRepository
import com.app.lira.data.repository.TransactionRepository
import com.app.lira.navigation.Routes
import com.app.lira.ui.components.lira.*
import com.app.lira.ui.screens.wallet.SubscriptionsData
import com.app.lira.ui.theme.CategoryPalette
import com.app.lira.ui.theme.LiraColors
import com.app.lira.ui.theme.LiraType
import com.app.lira.util.Money
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.roundToLong

/** Way in from Insights. */
@Composable
fun MonthSheetLink(modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(LiraColors.Surface1).liraClickable(onClick = onClick).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        CategoryIconBadge(Icons.Outlined.TableChart, CategoryPalette.Transport, 36.dp)
        Column(Modifier.weight(1f)) {
            Text("Month sheet", style = LiraType.BodyM.copy(fontWeight = FontWeight.SemiBold))
            Text("Every day by category", style = LiraType.BodyS.copy(fontSize = 12.sp, color = LiraColors.TextTertiary))
        }
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = LiraColors.TextTertiary, modifier = Modifier.size(20.dp))
    }
}

@Composable
fun MonthSheetScreen(navController: NavHostController, start: YearMonth) {
    val scope = rememberCoroutineScope()
    val home = CurrencyPreference.code
    val today = remember { LocalDate.now() }
    var monthKey by rememberSaveable { mutableStateOf(start.toString()) }
    val month = YearMonth.parse(monthKey)
    val months = remember { mutableStateMapOf<YearMonth, List<InsightEntry>>() }
    var catIds by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var error by remember { mutableStateOf<String?>(null) }
    /** day, and the column tapped (null = the whole day) */
    var open by remember { mutableStateOf<Pair<Int, String?>?>(null) }

    suspend fun load(m: YearMonth) {
        error = null
        TransactionRepository.getTransactionsForMonth(m)
            .onSuccess { rows -> months[m] = rows.mapNotNull { it.toInsightEntry() } }
            .onFailure { if (months[m] == null) error = it.message }
    }
    // On every month change, and again after editing an entry.
    LifecycleResumeEffect(month) {
        val job = scope.launch {
            launch { load(month) }
            launch { CategoryRepository.getCategories().onSuccess { l -> catIds = l.associate { it.name to it.id } } }
            launch { if (SubscriptionsData.report == null) SubscriptionsData.load() }
        }
        onPauseOrDispose { job.cancel() }
    }

    fun look(c: SheetColumn): CategoryLook = when (c.kind) {
        SheetColumn.Kind.Fixed -> CategoryLook(CategoryPalette.HomeBills, Icons.Outlined.Repeat)
        SheetColumn.Kind.Other -> CategoryLook(CategoryPalette.Other, Icons.Outlined.MoreHoriz)
        SheetColumn.Kind.Category -> CategoryStyle.look(catIds[c.name], c.name)
    }

    val entries = months[month]
    val report = SubscriptionsData.report
    val sheet = remember(entries, report, month) { entries?.let { e -> MonthSheet.build(month, e) { report?.isFixed(it) == true } } }

    LiraScreen {
        Column(Modifier.fillMaxSize().navigationBarsPadding()) {
            LiraTopBar(monthName(month), onBack = { navController.popBackStack() }) {
                IconCircleButton(Icons.Outlined.ChevronLeft, "Previous month", { open = null; monthKey = month.minusMonths(1).toString() }, background = Color.Transparent, tint = LiraColors.TextSecondary, size = 44.dp)
                if (month < YearMonth.from(today))
                    IconCircleButton(Icons.Outlined.ChevronRight, "Next month", { open = null; monthKey = month.plusMonths(1).toString() }, background = Color.Transparent, tint = LiraColors.TextSecondary, size = 44.dp)
                else Spacer(Modifier.size(44.dp))
            }
            when {
                sheet == null && error != null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    EmptyState(Icons.Outlined.TableChart, "Couldn't load this month", error, actionLabel = "Try again", onAction = { scope.launch { load(month) } })
                }
                sheet == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = LiraColors.TextSecondary, strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
                }
                else -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Totals(sheet, month == YearMonth.from(today), home)
                    Grid(sheet, today, ::look) { day, column -> open = day to column }
                    Legend(sheet, today, ::look, home)
                }
            }
        }
    }

    val picked = open
    if (picked != null && sheet != null && entries != null) {
        val (day, column) = picked
        val list = entries.filter { it.date.dayOfMonth == day && (column == null || sheet.columnOf[it.id] == column) }.sortedByDescending { it.amount }
        LiraSheet(onDismiss = { open = null }, title = dayHeading(month.atDay(day)) + if (column != null) " · $column" else "") {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
                if (list.isEmpty()) Text("Nothing logged that day.", style = LiraType.BodyM.copy(color = LiraColors.TextSecondary), modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
                val timed = list.any { it.timeLabel().isNotEmpty() }
                list.forEach { e ->
                    val l = if (e.income) CategoryLook(LiraColors.Lichen, Icons.Outlined.Payments) else CategoryStyle.look(e.categoryName?.let { catIds[it] }, e.categoryName)
                    TimelineRow(e.timeLabel(), e.title(), e.subtitle(), Money.format(e.amount, e.displayCurrency), l.icon, l.color, income = e.income, showTime = timed) {
                        open = null; navController.navigate(Routes.editTransaction(e.id))
                    }
                }
            }
        }
    }
}

@Composable
private fun Totals(s: MonthSheet, current: Boolean, home: String) {
    Column(
        Modifier.padding(horizontal = 12.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(LiraColors.Surface1).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Column {
            Text(if (current) "Left this month" else "Left over", style = LiraType.BodyS)
            Text(
                (if (s.left < 0) "−" else "") + Money.format(kotlin.math.abs(s.left), home), maxLines = 1,
                style = LiraType.AmountL.copy(color = if (s.left < 0) LiraColors.OverLimit else LiraColors.TextPrimary)
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Came in" to s.cameIn, "Fixed" to s.fixed, "Variable" to s.variable, "Saved" to s.saved).forEach { (label, v) ->
                Column(Modifier.weight(1f)) {
                    Text(label, style = LiraType.BodyS.copy(fontSize = 12.sp, color = LiraColors.TextTertiary))
                    Text(moneyWhole(v, home), style = LiraType.AmountXs, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun Grid(s: MonthSheet, today: LocalDate, look: (SheetColumn) -> CategoryLook, onTap: (Int, String?) -> Unit) {
    Column(
        Modifier.padding(horizontal = 12.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(LiraColors.Surface1).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Row(Modifier.height(28.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Spacer(Modifier.width(26.dp))
            s.columns.forEach { c ->
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { look(c).let { Icon(it.icon, c.name, tint = it.color, modifier = Modifier.size(18.dp)) } }
            }
            CellText("Total", LiraColors.TextTertiary, Modifier.width(46.dp))
        }
        for (day in 1..s.month.lengthOfMonth()) {
            val isToday = s.month.atDay(day) == today
            val future = s.month.atDay(day).isAfter(today)
            Row(Modifier.height(26.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Cell(Modifier.width(26.dp), if (isToday) LiraColors.TextPrimary else Color.Transparent, { onTap(day, null) }) {
                    CellText("$day", if (isToday) LiraColors.Base else LiraColors.TextTertiary)
                }
                s.columns.forEach { c ->
                    val v = s.cells[day]?.get(c.name) ?: 0.0
                    val color = if (v > 0) look(c).color.copy(alpha = (0.18f + (v / 400).toFloat()).coerceAtMost(0.62f)) else if (future) Color.Transparent else LiraColors.Surface2
                    Cell(Modifier.weight(1f), color, { onTap(day, if (v > 0) c.name else null) }) { if (v > 0) CellText(whole(v), LiraColors.TextPrimary) }
                }
                val total = s.dayTotal(day)
                Cell(Modifier.width(46.dp), Color.Transparent, { onTap(day, null) }) {
                    CellText(if (total > 0) whole(total) else if (future) "" else "0", if (total > 0) LiraColors.TextPrimary else LiraColors.TextDisabled, bold = total > 0)
                }
            }
        }
    }
}

/** What each colour means, with its total and the daily average, like the sheet's last line. */
@Composable
private fun Legend(s: MonthSheet, today: LocalDate, look: (SheetColumn) -> CategoryLook, home: String) {
    if (s.columns.isEmpty()) return
    val days = MonthSheet.daysSoFar(s.month, today)
    Column(Modifier.padding(horizontal = 12.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(LiraColors.Surface1).padding(horizontal = 16.dp, vertical = 8.dp)) {
        s.columns.forEach { c ->
            val l = look(c)
            Row(Modifier.height(44.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(l.icon, null, tint = l.color, modifier = Modifier.size(18.dp))
                Text(c.name, style = LiraType.BodyM, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (days > 0) Text("${Money.format(c.total / days, home)} a day", style = LiraType.BodyS.copy(fontSize = 12.sp, color = LiraColors.TextTertiary))
                Text(Money.format(c.total, home), style = LiraType.AmountXs.copy(fontSize = 15.sp), textAlign = TextAlign.End, modifier = Modifier.width(92.dp), maxLines = 1)
            }
        }
    }
}

@Composable
private fun Cell(modifier: Modifier, color: Color, onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(modifier.fillMaxHeight().clip(RoundedCornerShape(6.dp)).background(color).liraClickable(onClick = onClick), contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun CellText(text: String, color: Color, modifier: Modifier = Modifier, bold: Boolean = false) {
    Text(
        text, maxLines = 1, softWrap = false, textAlign = TextAlign.Center, modifier = modifier,
        style = LiraType.BodyS.copy(fontSize = 11.sp, color = color, fontFeatureSettings = "tnum", fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal)
    )
}

/** Whole euros; anything under one still shows as 1 so the cell doesn't read as empty. */
private fun whole(v: Double): String = v.roundToLong().coerceAtLeast(1).toString()

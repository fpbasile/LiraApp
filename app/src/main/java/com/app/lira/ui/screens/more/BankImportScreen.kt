package com.app.lira.ui.screens.more

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.QuestionMark
import androidx.compose.material.icons.outlined.SouthWest
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import com.app.lira.data.*
import com.app.lira.data.repository.CategoryRepository
import com.app.lira.navigation.HomeEvents
import com.app.lira.ui.components.lira.*
import com.app.lira.ui.theme.LiraColors
import com.app.lira.ui.theme.LiraType
import com.app.lira.util.Money
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** All of a merchant's lines, sorted in one tap. */
private data class Merchant(val key: String, val name: String, val income: Boolean, val count: Int, val total: Double)

private val RANGES = listOf("3 months", "12 months", "All")

/** Check what a bank file holds before it lands in Lira: sort the unknown merchants, then import. */
@Composable
fun BankImportScreen(navController: NavHostController) {
    val scope = rememberCoroutineScope()
    val file = remember { BankImporter.pending }
    var plan by remember { mutableStateOf<BankPlan?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var range by remember { mutableIntStateOf(2) }
    val picked = remember { mutableStateMapOf<String, BankChoice>() }
    var sorting by remember { mutableStateOf<Merchant?>(null) }
    var useBalance by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<BankImportResult?>(null) }

    fun close() { BankImporter.pending = null; navController.popBackStack() }

    LaunchedEffect(attempt) {
        if (file == null) { navController.popBackStack(); return@LaunchedEffect }
        error = null
        BankImporter.plan(file).onSuccess { plan = it }.onFailure { error = it.message }
    }
    // Leaving half-way through a save would hide how it ended.
    BackHandler(enabled = busy) {}

    LiraScreen {
        val p = plan
        val done = result
        when {
            done != null -> ImportDone(done, p!!, busy, error, onDone = ::close) {
                busy = true; error = null
                scope.launch {
                    BankImporter.undo(done).onSuccess { HomeEvents.dataChanged(); close() }.onFailure { error = it.message }
                    busy = false
                }
            }
            p == null -> Column(Modifier.fillMaxSize()) {
                LiraTopBar("Bank import", onBack = ::close)
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (error != null) EmptyState(Icons.Outlined.FileUpload, "Couldn't check your entries", error, actionLabel = "Try again", onAction = { attempt++ })
                    else CircularProgressIndicator(color = LiraColors.TextSecondary, strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
                }
            }
            p.fresh.isEmpty() -> Column(Modifier.fillMaxSize()) {
                LiraTopBar("Bank import", onBack = ::close)
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    EmptyState(Icons.Outlined.Check, "You're up to date", "Everything in this file is already in Lira.", actionLabel = "Done", onAction = ::close)
                }
            }
            else -> {
                val rows = remember(p, range) {
                    val start = when (range) { 0 -> p.file.to.minusMonths(3); 1 -> p.file.to.minusMonths(12); else -> LocalDate.MIN }
                    p.fresh.filter { it.date > start }
                }
                val merchants = remember(rows) {
                    rows.groupBy { it.key }.map { (k, v) -> Merchant(k, v.first().name, v.first().income, v.sumOf { it.count }, v.sumOf { it.amount }) }
                        .sortedByDescending { it.total }
                }
                fun choice(key: String) = picked[key] ?: p.suggested[key] ?: BankChoice.None
                // What was unknown stays on top while it's being sorted, so rows don't jump away under the finger.
                val unknown = merchants.filter { !it.income && p.suggested[it.key] == BankChoice.None }
                val left = unknown.count { it.key !in picked }
                val spending = merchants.filter { !it.income && p.suggested[it.key] != BankChoice.None }
                val incoming = merchants.filter { it.income }
                val kept = rows.filter { choice(it.key) != BankChoice.Skip }
                val anchor = BalanceRepository.cached()
                val canSetBalance = p.file.lastBalance != null && CurrencyPreference.code.equals("EUR", true) &&
                    (anchor == null || BankImporter.balanceAt(p.file.to) >= anchor.at)

                Column(Modifier.fillMaxSize().navigationBarsPadding()) {
                    LiraTopBar("Bank import", onBack = { if (!busy) close() })
                    LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 20.dp)) {
                        item {
                            Summary(kept, p)
                            SegmentedControl(RANGES, range, { range = it }, Modifier.padding(horizontal = 12.dp, vertical = 12.dp), height = 38.dp)
                        }
                        if (canSetBalance) item {
                            GroupCard {
                                ToggleRow("Set my balance to ${Money.format(p.file.lastBalance!!, "EUR")}", "From the file, on ${shortDay(p.file.to)}", useBalance) { useBalance = it }
                            }
                        }
                        section("To sort", if (left == 0) "All sorted" else "$left left · optional, tap to pick a category", unknown, p, ::choice) { sorting = it }
                        section("Spending", "Sorted for you, tap to change", spending, p, ::choice) { sorting = it }
                        section("Money in", null, incoming, p, ::choice) { sorting = it }
                    }
                    Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        error?.let { MessageLine(it) }
                        PrimaryButton(if (kept.isEmpty()) "Nothing to import" else "Import ${entries(kept.size)}", {
                            busy = true; error = null
                            scope.launch {
                                val all = merchants.associate { it.key to choice(it.key) }
                                BankImporter.import(p, rows, all, picked.toMap(), canSetBalance && useBalance)
                                    .onSuccess {
                                        CategoryRepository.getCategories().onSuccess { c -> MoreData.publishCategories(c) }
                                        HomeEvents.dataChanged(); result = it
                                    }
                                    .onFailure { error = it.message }
                                busy = false
                            }
                        }, Modifier.fillMaxWidth(), enabled = kept.isNotEmpty(), loading = busy)
                    }
                }

                sorting?.let { m ->
                    SortSheet(m, p, choice(m.key), onDismiss = { sorting = null }) { picked[m.key] = it; sorting = null }
                }
            }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.section(
    title: String, hint: String?, list: List<Merchant>, plan: BankPlan, choice: (String) -> BankChoice, onPick: (Merchant) -> Unit
) {
    if (list.isEmpty()) return
    item(key = "h-$title") {
        Column(Modifier.padding(top = 20.dp, bottom = 4.dp)) {
            SectionLabel(title)
            if (hint != null) Text(hint, style = LiraType.BodyS, modifier = Modifier.padding(horizontal = 20.dp))
        }
    }
    items(list, key = { it.key }) { m -> MerchantRow(m, plan, choice(m.key)) { onPick(m) } }
}

@Composable
private fun Summary(rows: List<BankRow>, plan: BankPlan) {
    Column(
        Modifier.padding(horizontal = 12.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(LiraColors.Surface1).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("NEW ENTRIES", style = LiraType.Caption)
            Text("%,d".format(rows.size), style = LiraType.AmountL)
            val dates = if (rows.isEmpty()) null else "${shortDay(rows.minOf { it.date })} – ${shortDay(rows.maxOf { it.date })}"
            val skipped = plan.alreadyLogged.size.takeIf { it > 0 }?.let { "$it already in Lira" }
            val bad = plan.file.unreadable.takeIf { it > 0 }?.let { "$it unreadable" }
            Text(listOfNotNull(dates, skipped, bad).joinToString(" · "), style = LiraType.BodyS)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Figure("Spent", rows.filter { !it.income }.sumOf { it.amount }, Modifier.weight(1f))
            Figure("Received", rows.filter { it.income }.sumOf { it.amount }, Modifier.weight(1f))
        }
    }
}

@Composable
private fun Figure(label: String, value: Double, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = LiraType.BodyS)
        Text(Money.format(value, "EUR"), style = LiraType.AmountXs, maxLines = 1)
    }
}

@Composable
private fun MerchantRow(m: Merchant, plan: BankPlan, choice: BankChoice, onClick: () -> Unit) {
    val skipped = choice == BankChoice.Skip
    val category = categoryOf(choice, plan)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).liraClickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        when {
            skipped -> CategoryIconBadge(Icons.Outlined.Block, LiraColors.TextTertiary, 36.dp, dashed = true)
            m.income -> CategoryIconBadge(Icons.Outlined.SouthWest, LiraColors.Lichen, 36.dp)
            category != null -> CategoryStyle.look(category.first, category.second).let { CategoryIconBadge(it.icon, it.color, 36.dp) }
            else -> CategoryIconBadge(Icons.Outlined.QuestionMark, LiraColors.TextTertiary, 36.dp, dashed = true)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                m.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = LiraType.BodyM.copy(fontWeight = FontWeight.Medium, color = if (skipped) LiraColors.TextTertiary else LiraColors.TextPrimary)
            )
            val what = when {
                skipped -> "Not imported"
                m.income -> "Income"
                category != null -> category.second
                else -> "No category"
            }
            Text("$what · ${m.count}×", maxLines = 1, overflow = TextOverflow.Ellipsis, style = LiraType.BodyS.copy(fontSize = 12.sp, color = LiraColors.TextTertiary))
        }
        Text(
            (if (m.income) "+" else "") + Money.format(m.total, "EUR"), maxLines = 1,
            style = LiraType.AmountXs.copy(fontSize = 15.sp, color = if (skipped) LiraColors.TextDisabled else LiraColors.TextPrimary)
        )
    }
}

/** (id, name) of the chosen category; id is null while it doesn't exist yet. */
private fun categoryOf(c: BankChoice, plan: BankPlan): Pair<Int?, String>? = when (c) {
    is BankChoice.Existing -> plan.categories.firstOrNull { it.id == c.id }?.let { it.id to it.name }
    is BankChoice.New -> null to c.name
    else -> null
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SortSheet(m: Merchant, plan: BankPlan, current: BankChoice, onDismiss: () -> Unit, onPick: (BankChoice) -> Unit) {
    LiraSheet(onDismiss = onDismiss, title = m.name) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text("${entries(m.count)} · ${Money.format(m.total, "EUR")} · Lira remembers this for next time.", style = LiraType.BodyS)
            if (!m.income) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                plan.categories.forEach { c ->
                    val look = CategoryStyle.look(c.id, c.name)
                    CategoryChip(c.name, look.icon, look.color, selected = current == BankChoice.Existing(c.id), onClick = { onPick(BankChoice.Existing(c.id)) })
                }
                plan.suggested.values.filterIsInstance<BankChoice.New>().distinct().forEach { n ->
                    val look = CategoryStyle.look(null, n.name)
                    CategoryChip(n.name, look.icon, look.color, selected = current == n, onClick = { onPick(n) })
                }
            }
            if (m.income) {
                if (current == BankChoice.Skip) SecondaryButton("Import as income", { onPick(BankChoice.None) }, Modifier.fillMaxWidth())
            } else if (current != BankChoice.None) SecondaryButton(if (current == BankChoice.Skip) "Import without a category" else "No category", { onPick(BankChoice.None) }, Modifier.fillMaxWidth())
            if (current != BankChoice.Skip) GhostButton("Don't import these", { onPick(BankChoice.Skip) }, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun ImportDone(r: BankImportResult, plan: BankPlan, busy: Boolean, error: String?, onDone: () -> Unit, onUndo: () -> Unit) {
    BackHandler(enabled = !busy, onBack = onDone)
    Column(Modifier.fillMaxSize().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp)) {
        Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            CategoryIconBadge(Icons.Outlined.Check, LiraColors.Lichen, 72.dp)
            Spacer(Modifier.height(20.dp))
            Text("${entries(r.added)} imported", style = LiraType.TitleL, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            Text(
                if (r.balanceSet) "Your balance is ${Money.format(plan.file.lastBalance!!, "EUR")} on ${shortDay(plan.file.to)}. Lira moves it from there."
                else "Next time, import a newer file: Lira skips what it already has.",
                style = LiraType.BodyM.copy(color = LiraColors.TextSecondary), textAlign = TextAlign.Center
            )
        }
        error?.let { MessageLine(it) }
        PrimaryButton("Done", onDone, Modifier.fillMaxWidth(), loading = busy)
        GhostButton("Undo this import", { if (!busy) onUndo() }, Modifier.fillMaxWidth())
    }
}

private fun entries(n: Int) = if (n == 1) "1 entry" else "%,d entries".format(n)

private fun shortDay(d: LocalDate): String = d.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.getDefault()))

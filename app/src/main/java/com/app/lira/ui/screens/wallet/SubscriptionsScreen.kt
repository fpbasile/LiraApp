package com.app.lira.ui.screens.wallet

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.TrendingDown
import androidx.compose.material.icons.automirrored.outlined.TrendingUp
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.EventRepeat
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.navigation.NavHostController
import com.app.lira.data.*
import com.app.lira.data.local.DataMode
import com.app.lira.data.repository.RecurringRepository
import com.app.lira.data.repository.TransactionRepository
import com.app.lira.navigation.Routes
import com.app.lira.ui.components.lira.*
import com.app.lira.ui.screens.insights.toInsightEntry
import com.app.lira.ui.theme.CategoryPalette
import com.app.lira.ui.theme.LiraColors
import com.app.lira.ui.theme.LiraType
import com.app.lira.util.Money
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/** Session copy of what goes out every month, shared by Wallet, the Subscriptions page and the month sheet. */
object SubscriptionsData {
    private var user: String? = null
    var report by mutableStateOf<SubscriptionReport?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    suspend fun load() {
        val u = DataMode.userKey()
        if (u != user) { user = u; report = null }
        // Newest 1000 entries: well over the year the finder looks at.
        val rows = TransactionRepository.getAllTransactions(1000).getOrElse { error = it.message; return }
        val recurring = RecurringRepository.getRecurring().getOrElse { error = it.message; return }
        val r = withContext(Dispatchers.Default) {
            val points = rows.mapNotNull { it.toInsightEntry() }
                .filter { it.countsAsSpend && it.recurringId == null && !it.description.isNullOrBlank() }
                .map { SpendPoint(it.date, it.amount, it.description!!, it.categoryName) }
            SubscriptionFinder.report(points, recurring, AppPrefs.confirmedSubscriptions, AppPrefs.rejectedSubscriptions, LocalDate.now())
        }
        if (u == DataMode.userKey()) { report = r; error = null }
    }

    suspend fun answer(key: String, yes: Boolean) {
        AppPrefs.confirmedSubscriptions = if (yes) AppPrefs.confirmedSubscriptions + key else AppPrefs.confirmedSubscriptions - key
        AppPrefs.rejectedSubscriptions = if (yes) AppPrefs.rejectedSubscriptions - key else AppPrefs.rejectedSubscriptions + key
        load()
    }
}

private val TINTS = listOf(
    CategoryPalette.HomeBills, CategoryPalette.Groceries, CategoryPalette.Transport, CategoryPalette.Shopping,
    CategoryPalette.EatingOut, CategoryPalette.Health, CategoryPalette.Stays, CategoryPalette.Fun, CategoryPalette.Other
)

private fun iconOf(name: String, category: String?): ImageVector {
    val n = " ${BankLabels.normalize(name)} "
    fun has(vararg w: String) = w.any { " $it" in n }
    return when {
        has("rent ", "loyer", "cu ", "residence", "mortgage") -> Icons.Outlined.Home
        has("edf", "engie", "electric", "energy", "power") -> Icons.Outlined.Bolt
        has("sfr", "red by", "orange", "bouygues", "free", "mobile", "phone") -> Icons.Outlined.PhoneAndroid
        has("insurance", "assurance", "home insurance", "mutuelle") -> Icons.Outlined.Shield
        has("bank") -> Icons.Outlined.AccountBalance
        else -> CategoryStyle.look(null, name).icon.takeIf { it != CategoryStyle.look(null, null).icon }
            ?: category?.let { CategoryStyle.look(null, it).icon } ?: Icons.Outlined.Repeat
    }
}

private fun day(d: LocalDate): String = d.format(DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH))

/** Wallet's way in: what leaves every month, and what's next. */
@Composable
fun SubscriptionsCard(home: String, onClick: () -> Unit) {
    val r = SubscriptionsData.report
    val today = LocalDate.now()
    Row(
        Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(LiraColors.Surface1)
            .liraClickable(onClick = onClick).padding(20.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        CategoryIconBadge(Icons.Outlined.EventRepeat, CategoryPalette.HomeBills, 40.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Subscriptions", style = LiraType.BodyL.copy(fontWeight = FontWeight.SemiBold))
            val next = r?.active?.firstOrNull { !it.next.isBefore(today) }
            Text(
                when {
                    r == null -> "Rent, bills, phone…"
                    next != null -> "Next: ${next.name}, ${day(next.next)}"
                    r.questions.isNotEmpty() -> "${r.questions.size} to check"
                    else -> "Nothing spotted yet"
                },
                style = LiraType.BodyS, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        if (r != null && r.active.isNotEmpty()) Column(horizontalAlignment = Alignment.End) {
            Text(Money.format(r.monthly, home), style = LiraType.AmountXs, maxLines = 1)
            Text("a month", style = LiraType.BodyS.copy(fontSize = 12.sp, color = LiraColors.TextTertiary))
        }
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = LiraColors.TextTertiary, modifier = Modifier.size(20.dp))
    }
}

/** What goes out every month: total, calendar of what's next, price changes, and a few yes/no questions. */
@Composable
fun SubscriptionsScreen(navController: NavHostController) {
    val scope = rememberCoroutineScope()
    val home = CurrencyPreference.code
    val today = remember { LocalDate.now() }
    val r = SubscriptionsData.report
    var open by remember { mutableStateOf<Subscription?>(null) }
    // Also on return from editing a recurring item.
    LifecycleResumeEffect(Unit) {
        val job = scope.launch { SubscriptionsData.load() }
        onPauseOrDispose { job.cancel() }
    }

    LiraScreen {
        Column(Modifier.fillMaxSize().navigationBarsPadding()) {
            LiraTopBar("Subscriptions", onBack = { navController.popBackStack() }) {
                IconCircleButton(Icons.Outlined.Add, "Add a subscription", { navController.navigate(Routes.recurringEdit()) }, background = Color.Transparent)
            }
            when {
                r == null && SubscriptionsData.error != null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    EmptyState(Icons.Outlined.EventRepeat, "Couldn't load your payments", SubscriptionsData.error, actionLabel = "Try again", onAction = { scope.launch { SubscriptionsData.load() } })
                }
                r == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = LiraColors.TextSecondary, strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
                }
                r.active.isEmpty() && r.questions.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    EmptyState(
                        Icons.Outlined.EventRepeat, "No subscriptions yet",
                        "Lira spots them after three monthly payments. Import your bank file to find them now, or add one yourself.",
                        actionLabel = "Add a subscription", onAction = { navController.navigate(Routes.recurringEdit()) }
                    )
                }
                else -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
                    // Colour follows price order, so the bar and the list read as one.
                    val tint = r.active.sortedByDescending { it.monthly }.mapIndexed { i, s -> s.key to TINTS[i.coerceAtMost(TINTS.lastIndex)] }.toMap()
                    if (r.active.isNotEmpty()) Total(r, tint, home)

                    val late = r.active.filter { it.late(today) }
                    Group("Not seen yet", late) { s ->
                        PaymentRow(iconOf(s.name, s.category), tint.getValue(s.key), s.name, "Expected around ${day(s.next)}", Money.format(s.amount, home)) { open = s }
                    }
                    Group("Coming up", r.active - late.toSet()) { s ->
                        PaymentRow(
                            iconOf(s.name, s.category), tint.getValue(s.key), s.name,
                            if (s.recurringId != null) "${day(s.next)} · logged for you" else "Around ${day(s.next)}", Money.format(s.amount, home)
                        ) { open = s }
                    }
                    Group("Price changes", r.changed) { s ->
                        val up = s.amount > s.previousAmount!!
                        PaymentRow(
                            if (up) Icons.AutoMirrored.Outlined.TrendingUp else Icons.AutoMirrored.Outlined.TrendingDown,
                            if (up) CategoryPalette.EatingOut else LiraColors.Lichen,
                            "${s.name} went ${if (up) "up" else "down"}",
                            "${Money.format(s.previousAmount, home)} to ${Money.format(s.amount, home)} since ${s.changedOn!!.format(DateTimeFormatter.ofPattern("MMMM", Locale.ENGLISH))}",
                            (if (up) "+" else "−") + Money.format(abs(s.amount - s.previousAmount), home)
                        ) { open = s }
                    }
                    Group("Is this a subscription?", r.questions) { q ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CategoryIconBadge(iconOf(q.name, q.category), LiraColors.TextSecondary, 36.dp)
                            Column(Modifier.weight(1f)) {
                                Text(q.name, style = LiraType.BodyM.copy(fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "${Money.format(q.amount, home)} on ${day(q.lastPaid)}" + if (q.varies) " · amount varies" else "",
                                    style = LiraType.BodyS.copy(fontSize = 12.sp, color = LiraColors.TextTertiary)
                                )
                            }
                            Answer("No") { scope.launch { SubscriptionsData.answer(q.key, false) } }
                            Answer("Yes") { scope.launch { SubscriptionsData.answer(q.key, true) } }
                        }
                    }
                }
            }
        }
    }

    open?.let { s ->
        LiraSheet(onDismiss = { open = null }, title = s.name) {
            Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Fact("Price", Money.format(s.amount, home))
                Fact("Over a year", Money.format(s.monthly * 12, home))
                s.lastPaid?.let { Fact("Last paid", day(it)) }
                Fact("Next", (if (s.recurringId == null) "around " else "") + day(s.next))
                Spacer(Modifier.height(2.dp))
                if (s.recurringId != null) SecondaryButton("Edit", { open = null; navController.navigate(Routes.recurringEdit(s.recurringId)) }, Modifier.fillMaxWidth())
                else SecondaryButton("Not a subscription", { open = null; scope.launch { SubscriptionsData.answer(s.key, false) } }, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun Total(r: SubscriptionReport, tint: Map<String, Color>, home: String) {
    Column(
        Modifier.padding(horizontal = 12.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(LiraColors.Surface1).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text("Every month", style = LiraType.BodyS)
        Text(Money.format(r.monthly, home), style = LiraType.AmountL, maxLines = 1)
        Text("${Money.format(r.monthly * 12, home, trimZeros = true)} a year · ${r.active.size} active", style = LiraType.BodyS)
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            r.active.filter { it.monthly > 0 }.sortedByDescending { it.monthly }.forEach { s ->
                Box(Modifier.weight((s.monthly / r.monthly).toFloat().coerceAtLeast(0.015f)).fillMaxHeight().background(tint.getValue(s.key)))
            }
        }
    }
}

@Composable
private fun <T> Group(title: String, list: List<T>, row: @Composable (T) -> Unit) {
    if (list.isEmpty()) return
    Spacer(Modifier.height(16.dp))
    SectionLabel(title)
    Column(Modifier.padding(horizontal = 12.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(LiraColors.Surface1).padding(vertical = 4.dp)) {
        list.forEach { row(it) }
    }
}

@Composable
private fun PaymentRow(icon: ImageVector, color: Color, title: String, subtitle: String, amount: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).liraClickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        CategoryIconBadge(icon, color, 36.dp)
        Column(Modifier.weight(1f)) {
            Text(title, style = LiraType.BodyM.copy(fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = LiraType.BodyS.copy(fontSize = 12.sp, color = LiraColors.TextTertiary))
        }
        Text(amount, style = LiraType.AmountXs, maxLines = 1)
    }
}

@Composable
private fun Answer(text: String, onClick: () -> Unit) {
    Box(
        Modifier.height(40.dp).clip(CircleShape).background(LiraColors.Surface3).liraClickable(onClick = onClick).padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center
    ) { Text(text, style = LiraType.Label) }
}

@Composable
private fun Fact(label: String, value: String) {
    Row {
        Text(label, style = LiraType.BodyM.copy(color = LiraColors.TextSecondary), modifier = Modifier.weight(1f))
        Text(value, style = LiraType.BodyM.copy(fontWeight = FontWeight.Medium))
    }
}

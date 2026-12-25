package app.platelog.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private val WEEKDAYS = listOf("S", "M", "T", "W", "T", "F", "S")

/**
 * The top of the diary, like a phone calendar: the month name (tap to open the whole month), buttons for history,
 * today and settings, and a week strip or month grid that swipes and always follows the chosen day.
 */
@Composable
fun CalendarHeader(s: UiState, vm: AppViewModel) {
    val p = LocalPalette.current
    val day = s.today.day
    val today = LocalDate.now()
    var month by rememberSaveable { mutableStateOf(false) }
    val weeks = rememberPagerState(weekPage(day, today)) { WEEK_PAGES }
    val months = rememberPagerState(monthPage(day, today)) { MONTH_PAGES }
    LaunchedEffect(day, today) { weeks.scrollToPage(weekPage(day, today)) }
    LaunchedEffect(day, today, month) { months.scrollToPage(monthPage(day, today)) }
    BackHandler(month) { month = false }

    // The title names what is on screen, which after a swipe is not necessarily the chosen day.
    val shown = if (month) monthOfPage(months.currentPage, today).atDay(1) else {
        val start = weekOfPage(weeks.currentPage, today)
        if (day >= start && day < start.plusDays(7)) day else start.plusDays(3)
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                shown.format(DateTimeFormatter.ofPattern(if (shown.year == today.year) "MMMM" else "MMM yyyy", Locale.ENGLISH)) + if (month) "  ▴" else "  ▾",
                fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, color = p.text,
                modifier = Modifier.clip(CircleShape).clickable(onClickLabel = if (month) "Show one week" else "Show the month") { month = !month }
                    .padding(horizontal = 6.dp, vertical = 8.dp),
            )
            Spacer(Modifier.weight(1f))
            if (day != today) TextButton({ vm.showDay(today) }) { Text("Today", color = p.accent, fontWeight = FontWeight.Bold) }
            Pill("🔍", "Food history and search") { vm.open(Screen.History) }
            Pill("⚙️", "Settings and goals") { vm.open(Screen.Settings) }
        }
        Row(Modifier.fillMaxWidth()) {
            WEEKDAYS.forEach { Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { Text(it, color = p.muted, fontSize = 12.sp) } }
        }
        if (month) {
            HorizontalPager(months, Modifier.height(CELL * 6), verticalAlignment = Alignment.Top) { page ->
                val ym = monthOfPage(page, today)
                val first = ym.atDay(1)
                val offset = first.dayOfWeek.value % 7 // Sunday first
                Column {
                    for (week in 0 until 6) Row(Modifier.fillMaxWidth().height(CELL)) {
                        for (i in 0 until 7) {
                            val n = week * 7 + i - offset
                            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                if (n in 0 until ym.lengthOfMonth()) DayCell(first.plusDays(n.toLong()), day, today, s.today.logged) { vm.showDay(it); month = false }
                            }
                        }
                    }
                }
            }
        } else {
            HorizontalPager(weeks) { page ->
                val start = weekOfPage(page, today)
                Row(Modifier.fillMaxWidth().height(CELL)) {
                    for (i in 0 until 7) Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        DayCell(start.plusDays(i.toLong()), day, today, s.today.logged, vm::showDay)
                    }
                }
            }
        }
    }
}

private val CELL = 46.dp

@Composable
private fun DayCell(d: LocalDate, chosen: LocalDate, today: LocalDate, logged: Set<String>, onPick: (LocalDate) -> Unit) {
    val p = LocalPalette.current
    val isChosen = d == chosen
    val has = d.toString() in logged
    Column(
        Modifier.size(42.dp).clip(CircleShape)
            .then(if (isChosen) Modifier.background(Brush.linearGradient(listOf(p.gradA, p.gradB))) else Modifier)
            .then(if (d == today && !isChosen) Modifier.border(2.dp, p.accent, CircleShape) else Modifier)
            .clickable(enabled = d <= today) { onPick(d) }.alpha(if (d > today) 0.35f else 1f)
            .semantics {
                contentDescription = d.format(DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH)) + if (has) ", has food" else ""
                selected = isChosen
            },
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("${d.dayOfMonth}", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = if (isChosen) Color.White else p.text)
        Box(Modifier.size(5.dp).clip(CircleShape).background(if (!has) Color.Transparent else if (isChosen) Color.White else p.accent))
    }
}

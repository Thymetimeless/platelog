package app.platelog.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Every food ever logged, newest day first, with search by name. Like a calendar's schedule view. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HistoryScreen(s: UiState, vm: AppViewModel) {
    val p = LocalPalette.current
    var query by rememberSaveable { mutableStateOf("") }
    val found = s.today.history.filter { it.name.contains(query.trim(), ignoreCase = true) }
    val days = found.groupBy { it.date } // history is already newest first
    BackHandler { vm.open(Screen.Today) }

    Column(Modifier.fillMaxSize().background(p.bg).safeDrawingPadding().imePadding()) {
        Column(Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Pill("‹", "Back") { vm.open(Screen.Today) }
                Text("History", fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, color = p.text, modifier = Modifier.padding(start = 10.dp))
            }
            OutlinedTextField(query, { query = it.take(80) }, Modifier.fillMaxWidth(), singleLine = true,
                shape = RoundedCornerShape(16.dp), label = { Text("Search food") })
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (days.isEmpty()) item {
                Text(if (query.isBlank()) "Nothing logged yet." else "No food matches \"${query.trim()}\".", color = p.muted)
            }
            days.forEach { (date, list) ->
                stickyHeader(key = date) {
                    val d = runCatching { LocalDate.parse(date) }.getOrNull()
                    Row(
                        Modifier.fillMaxWidth().background(p.bg).clickable(enabled = d != null, onClickLabel = "Open this day") {
                            d?.let { vm.showDay(it); vm.open(Screen.Today) }
                        }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(d?.format(DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH)) ?: date,
                            fontWeight = FontWeight.ExtraBold, color = p.text, modifier = Modifier.weight(1f))
                        // While searching, the total covers only the matches, so it is left out.
                        if (query.isBlank()) Text("${AppViewModel.fmt(list.sumOf { it.nutrients.kcal })} kcal", color = p.muted, fontSize = 13.sp)
                    }
                }
                items(list, key = { it.id }) { e -> FoodRow(e) { vm.editFromHistory(e) } }
            }
        }
    }
}

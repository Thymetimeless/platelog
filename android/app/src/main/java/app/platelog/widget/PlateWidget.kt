package app.platelog.widget

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import app.platelog.Diary
import app.platelog.MainActivity
import app.platelog.data.Entry
import app.platelog.data.Goals
import app.platelog.data.Nutrients
import app.platelog.ui.DarkPalette
import app.platelog.ui.LightPalette
import app.platelog.ui.litres
import app.platelog.ui.Palette
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

private val REV = intPreferencesKey("rev")
private val PAD = 12.dp

/** What the widget shows, read from the same diary as the app. */
private data class Day(val total: Nutrients, val goals: Goals, val water: Int, val entries: List<Entry>, val signedIn: Boolean)

private fun today(context: Context): Day {
    val repo = Diary.repo(context)
    val date = LocalDate.now().toString()
    val entries = repo.entriesOn(date)
    return Day(entries.fold(Nutrients.ZERO) { a, e -> a + e.nutrients }, repo.goals(), repo.water(date), entries, Diary.api(context).hasSession)
}

/** Widget look: follows the phone's light/dark mode, or a fixed choice, with an adjustable background. */
object WidgetLook {
    const val THEME = "widget_theme" // system | light | dark | clear
    const val ALPHA = "widget_alpha" // background opacity 0..100

    fun palette(context: Context): Palette {
        val theme = Diary.prefs(context).getString(THEME, "system")
        val night = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        return when (theme) {
            "light" -> LightPalette
            "dark", "clear" -> DarkPalette // see-through sits on wallpapers, where light text reads best
            else -> if (night) DarkPalette else LightPalette
        }
    }

    fun background(context: Context, p: Palette): Color {
        val prefs = Diary.prefs(context)
        if (prefs.getString(THEME, "system") == "clear") return Color(0x01000000) // invisible, but stops One UI adding its own card
        return p.bg.copy(alpha = prefs.getInt(ALPHA, 100).coerceIn(0, 100) / 100f)
    }
}

class PlateWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent { Content() }
    }

    companion object {
        /** Draws every placed widget again from the diary (after any change, and on a timer for midnight). */
        suspend fun redraw(context: Context) {
            val ids = runCatching { GlanceAppWidgetManager(context).getGlanceIds(PlateWidget::class.java) }.getOrDefault(emptyList())
            for (id in ids) {
                updateAppWidgetState(context, id) { it[REV] = (it[REV] ?: 0) + 1 }
                PlateWidget().update(context, id)
            }
        }
    }
}

class PlateWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = PlateWidget()

    override fun onUpdate(context: Context, appWidgetManager: android.appwidget.AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        WidgetWorker.schedule(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        WidgetWorker.cancel(context) // the last widget was removed
    }
}

/** +1 glass of water, straight from the widget; sent to the server in the background. */
class AddWater : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val repo = Diary.repo(context)
        val date = LocalDate.now().toString()
        repo.setWater(date, repo.water(date) + 1)
        PlateWidget.redraw(context)
        SyncWorker.enqueue(context)
    }
}

private fun style(c: Color, size: Int, bold: Boolean = false) =
    TextStyle(color = ColorProvider(c), fontSize = size.sp, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal)

private fun open(what: String? = null) =
    if (what == null) actionStartActivity<MainActivity>() else actionStartActivity<MainActivity>(actionParametersOf(MainActivity.OPEN_KEY to what))

@Composable
private fun Content() {
    val context = LocalContext.current
    currentState<Preferences>()[REV] // read so a redraw recomposes with fresh data
    val p = WidgetLook.palette(context)
    val day = today(context)
    val size = LocalSize.current
    val root = GlanceModifier.fillMaxSize().cornerRadius(24.dp).background(WidgetLook.background(context, p))

    Box(root.padding(PAD)) {
        when {
            !day.signedIn -> Column(GlanceModifier.fillMaxSize().clickable(open()), verticalAlignment = Alignment.CenterVertically) {
                Text("Kalculator", style = style(p.muted, 12))
                Text("Open the app and sign in.", style = style(p.text, 14, bold = true))
            }
            size.height < 110.dp -> Line(day, p, wide = size.width >= 240.dp)
            size.width < 240.dp -> Square(day, p)
            else -> Wide(day, p, large = size.height >= 260.dp)
        }
    }
}

private fun left(day: Day) = day.goals.kcal - day.total.kcal
private fun fmt(v: Double) = app.platelog.ui.AppViewModel.fmt(v)

@Composable
private fun KcalText(day: Day, p: Palette, big: Int) {
    val l = left(day)
    Column {
        Text(fmt(abs(l)), style = style(if (l < 0) p.danger else p.text, big, bold = true), maxLines = 1)
        Text(if (l < 0) "kcal over" else "kcal left", style = style(p.muted, 12), maxLines = 1)
    }
}

/** 2x1 and 4x1: the number, and on 4x1 the protein still to go and the camera button. */
@Composable
private fun Line(day: Day, p: Palette, wide: Boolean) {
    Row(GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
        Box(GlanceModifier.defaultWeight().clickable(open())) {
            if (wide) {
                val protein = fmt((day.goals.protein - day.total.protein).coerceAtLeast(0.0))
                Column {
                    Text("${fmt(left(day).coerceAtLeast(0.0))} kcal left", style = style(p.text, 20, bold = true), maxLines = 1)
                    Text("Protein $protein g to go · Water ${day.water}/${day.goals.water} (${litres(day.water)} L)", style = style(p.muted, 12), maxLines = 1)
                }
            } else KcalText(day, p, 24)
        }
        if (wide) {
            Button("📷", "Log a meal photo", p, open("camera"))
            Spacer(GlanceModifier.width(6.dp))
            Button("💧", "Add a glass of water", p, actionRunCallback<AddWater>())
        }
    }
}

/** 2x2: the ring with the number inside, camera and water below. */
@Composable
private fun Square(day: Day, p: Palette) {
    val size = LocalSize.current
    val ring = (min(size.width.value, size.height.value - 44) - PAD.value * 2).coerceAtLeast(56f).dp
    Column(GlanceModifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Ring(day, p, ring)
        Spacer(GlanceModifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button("📷", "Log a meal photo", p, open("camera"))
            Spacer(GlanceModifier.width(8.dp))
            Button("💧", "Add a glass of water", p, actionRunCallback<AddWater>())
        }
    }
}

/** 4x2: ring left; carbs, protein, fat and the buttons right. 4x4 adds water and today's food. */
@Composable
private fun Wide(day: Day, p: Palette, large: Boolean) {
    val size = LocalSize.current
    val inner = size.width - PAD * 2
    val ring = min((if (large) 150f else size.height.value - PAD.value * 2), inner.value * 0.42f).dp
    val right = inner - ring - 12.dp
    Column(GlanceModifier.fillMaxSize()) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Ring(day, p, ring)
            Spacer(GlanceModifier.width(12.dp))
            Column(GlanceModifier.defaultWeight()) {
                Macro("Carbs", day.total.carbs, day.goals.carbs, p.carbsInk, p.carbsBar, p.line, right)
                Macro("Protein", day.total.protein, day.goals.protein, p.proteinInk, p.proteinBar, p.line, right)
                Macro("Fat", day.total.fat, day.goals.fat, p.fatInk, p.fatBar, p.line, right)
                Spacer(GlanceModifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button("📷", "Log a meal photo", p, open("camera"))
                    Spacer(GlanceModifier.width(6.dp))
                    Button("🏷️", "Scan a barcode", p, open("scan"))
                    Spacer(GlanceModifier.width(6.dp))
                    Button("💧", "Add a glass of water", p, actionRunCallback<AddWater>())
                }
            }
        }
        if (large) {
            Spacer(GlanceModifier.height(10.dp))
            Text("Water ${day.water} / ${day.goals.water} glasses · ${litres(day.water)} L", style = style(p.waterInk, 13, bold = true))
            Spacer(GlanceModifier.height(8.dp))
            Text("Today", style = style(p.muted, 12))
            val rows = ((size.height.value - 290) / 24).toInt().coerceIn(1, 6)
            if (day.entries.isEmpty()) Text("Nothing logged yet.", style = style(p.muted, 13))
            day.entries.takeLast(rows).forEach { e ->
                Row(GlanceModifier.fillMaxWidth().padding(vertical = 2.dp).clickable(open()), verticalAlignment = Alignment.CenterVertically) {
                    Text(e.time, style = style(p.muted, 12), modifier = GlanceModifier.width(44.dp))
                    Text(e.name, style = style(p.text, 13), maxLines = 1, modifier = GlanceModifier.defaultWeight())
                    Text("${fmt(e.nutrients.kcal)} kcal", style = style(p.accent, 13, bold = true), maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun Ring(day: Day, p: Palette, side: Dp) {
    val context = LocalContext.current
    val px = (side.value * context.resources.displayMetrics.density).toInt().coerceAtLeast(40)
    val share = (day.total.kcal / day.goals.kcal).toFloat().coerceIn(0f, 1f)
    Box(GlanceModifier.size(side).clickable(open()), contentAlignment = Alignment.Center) {
        Image(ImageProvider(ringBitmap(px, share, p)), contentDescription = "${fmt(left(day))} kcal left", modifier = GlanceModifier.fillMaxSize(), contentScale = ContentScale.Fit)
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            val l = left(day)
            Text(fmt(abs(l)), style = style(if (l < 0) p.danger else p.text, if (side >= 110.dp) 26 else 18, bold = true), maxLines = 1)
            Text(if (l < 0) "kcal over" else "kcal left", style = style(p.muted, 11), maxLines = 1)
        }
    }
}

@Composable
private fun Macro(name: String, grams: Double, goal: Int, ink: Color, bar: Color, track: Color, width: Dp) {
    val f = if (goal > 0) (grams / goal).toFloat().coerceIn(0f, 1f) else 0f
    Column(GlanceModifier.fillMaxWidth().padding(bottom = 3.dp)) {
        Text("$name ${fmt(grams)} / $goal g", style = style(ink, 12, bold = true), maxLines = 1)
        Box(GlanceModifier.width(width).height(6.dp).cornerRadius(3.dp).background(track)) {
            // Widgets cannot size by weight, so the filled part gets an exact width.
            if (f > 0) Box(GlanceModifier.width(width * f).height(6.dp).cornerRadius(3.dp).background(bar)) {}
        }
    }
}

@Composable
private fun Button(icon: String, label: String, p: Palette, action: androidx.glance.action.Action) {
    Box(
        GlanceModifier.size(40.dp).cornerRadius(14.dp).background(p.peachBg).clickable(action).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Text(icon, style = style(p.text, 18)) }
}

/** The kcal ring as a picture (widgets cannot draw arcs): track plus an orange-to-pink arc. */
private fun ringBitmap(px: Int, share: Float, p: Palette): Bitmap {
    val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    val stroke = px * 0.1f
    val r = RectF(stroke / 2, stroke / 2, px - stroke / 2, px - stroke / 2)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = stroke; strokeCap = Paint.Cap.ROUND }
    paint.color = p.line.toArgb()
    c.drawArc(r, 0f, 360f, false, paint)
    if (share > 0) {
        paint.shader = LinearGradient(0f, 0f, px.toFloat(), px.toFloat(), p.gradA.toArgb(), p.gradB.toArgb(), Shader.TileMode.CLAMP)
        c.drawArc(r, -90f, 360f * share, false, paint)
    }
    return bmp
}

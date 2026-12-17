package com.unscroll.app

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

private val BG = Color(0xFF12142B)
private val PANEL = Color(0xFF1D2042)
private val MUTED = Color(0xFFA9ABC9)
private val ACCENT = Color(0xFFFFB86B)
private val GOOD = Color(0xFF7BE0A6)

@Composable
fun UnscrollTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = darkColorScheme(primary = ACCENT, onPrimary = Color(0xFF2A1408), background = BG, surface = PANEL),
    content = content,
)

class MainActivity : ComponentActivity() {
    private var resumes by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store(this).ensureInit(System.currentTimeMillis())
        setContent { UnscrollTheme { Dashboard(resumes) } }
    }

    override fun onResume() {
        super.onResume()
        resumes++
    }
}

private data class Snapshot(
    val usageAccess: Boolean,
    val serviceOn: Boolean,
    val todayMin: List<Pair<String, Int>>,
    val nightUsedMin: Int?,
    val nightEnd: Long,
    val morningUntil: Long,
    val studyUntil: Long,
    val dndAccess: Boolean,
)

private fun snapshot(ctx: Context): Snapshot {
    val usage = UsageSource.hasAccess(ctx)
    val on = isGuardServiceOn(ctx)
    val store = Store(ctx)
    val now = System.currentTimeMillis()
    val rules = Rules()
    val dnd = Dnd.hasAccess(ctx)
    if (!usage) return Snapshot(false, on, emptyList(), null, 0, store.morningLockUntil, store.studyUntil, dnd)
    val events = UsageSource.events(ctx, now - LOOKBACK_MS, now)
    val today = Apps.groups.map {
        it.label to (UsageMath.foregroundMs(events, it.packages, rules.startOfDay(now), now) / MIN_MS).toInt()
    }
    val night = rules.nightWindow(now)
    val nightUsed = night?.let { (UsageMath.foregroundMs(events, Apps.allPackages, it.start, now) / MIN_MS).toInt() }
    return Snapshot(true, on, today, nightUsed, night?.end ?: 0, store.morningLockUntil, store.studyUntil, dnd)
}

@Composable
private fun Dashboard(resumes: Int) {
    val ctx = LocalContext.current
    var ticks by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            ticks++
        }
    }
    var started by remember { mutableIntStateOf(0) }
    val s = remember(resumes, ticks, started) { snapshot(ctx) }
    val now = System.currentTimeMillis()

    Column(
        Modifier
            .fillMaxSize()
            .background(BG)
            .verticalScroll(rememberScrollState())
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        Text("Unscroll", color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.Bold)
        Text("Instagram and TikTok, on your terms.", color = MUTED, fontSize = 16.sp)

        if (!s.usageAccess || !s.serviceOn) {
            Panel {
                Text("Finish setup", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                Step(
                    1, "Allow usage access",
                    "Find Unscroll and switch it on. This lets it count your minutes and tell when you've been asleep.",
                    s.usageAccess,
                ) { ctx.openSettings(Settings.ACTION_USAGE_ACCESS_SETTINGS, withPackage = true) }
                Step(
                    2, "Turn on Unscroll in Accessibility",
                    "Tap Unscroll under \"Downloaded apps\" and switch it on. This is what lets it close Instagram and TikTok.",
                    s.serviceOn,
                ) { ctx.openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS) }
                if (!s.serviceOn) {
                    Text(
                        "Switch greyed out (\"Restricted setting\")? Open App info, tap ⋮ in the top corner, " +
                            "choose \"Allow restricted settings\", then try step 2 again.",
                        color = MUTED, fontSize = 14.sp, lineHeight = 20.sp,
                    )
                    TextButton(onClick = { ctx.openSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, withPackage = true) }) {
                        Text("Open App info")
                    }
                }
            }
        }

        if (s.usageAccess) {
            Panel {
                Label("Right now")
                val nightUsed = s.nightUsedMin
                val status = when {
                    s.studyUntil > now -> "📚  Studying until ${formatClock(s.studyUntil)}"
                    Rules().pauseEnd(now) != null -> "🎉  Free time. Limits come back at ${formatClock(Rules().pauseEnd(now)!!)}."
                    s.morningUntil > now -> "☀️  Morning lock until ${formatClock(s.morningUntil)}"
                    nightUsed != null && nightUsed >= Limits.NIGHT_BUDGET_MIN -> "🌙  Locked until morning"
                    nightUsed != null -> "🌙  Night mode: $nightUsed of ${Limits.NIGHT_BUDGET_MIN} min used"
                    else -> "All clear"
                }
                Text(status, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            }
            Panel {
                Label("Today")
                s.todayMin.forEach { (label, used) ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(label, color = Color.White, fontSize = 16.sp)
                        Text("${used.coerceAtMost(Limits.DAILY_MIN_PER_APP)} / ${Limits.DAILY_MIN_PER_APP} min", color = MUTED, fontSize = 16.sp)
                    }
                    LinearProgressIndicator(
                        progress = { (used.toFloat() / Limits.DAILY_MIN_PER_APP).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(8.dp),
                        color = if (used >= Limits.DAILY_MIN_PER_APP) Color(0xFFFF6B6B) else ACCENT,
                        trackColor = Color(0xFF2C3060),
                    )
                }
            }
        }

        if (s.usageAccess && s.serviceOn) {
            StudyPanel(s, now) { started++ }
        }

        Panel {
            Label("The rules")
            Rule("☀️", "Mornings", "After 6+ hours without your phone, opening Instagram or TikTok shows a wake-up reminder, then keeps them locked for an hour.")
            Rule("🌙", "After 11 PM", "30 minutes total across both apps, then they're locked until morning.")
            Rule("⏳", "Every day", "1 hour of Instagram and 1 hour of TikTok.")
            Rule("📚", "Study mode", "Lock them yourself for as long as you pick, with Do Not Disturb if you want.")
            Rule("🔒", "No way around it", "No extend buttons. While you're locked out (and all night), Unscroll's settings and uninstall screens close themselves.")
        }
    }
}

@Composable
private fun StudyPanel(s: Snapshot, now: Long, onStarted: () -> Unit) {
    val ctx = LocalContext.current
    var minutes by remember { mutableIntStateOf(60) }
    var dnd by remember { mutableStateOf(true) }
    var confirming by remember { mutableStateOf(false) }

    Panel {
        Label("Study mode")
        if (s.studyUntil > now) {
            Text("📚  Locked until ${formatClock(s.studyUntil)}", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Text("${formatDuration(s.studyUntil - now)} to go. Instagram and TikTok stay locked until then.", color = MUTED, fontSize = 14.sp)
            return@Panel
        }
        Text("Lock Instagram and TikTok while you study. Once it starts, you can't cancel it.", color = MUTED, fontSize = 14.sp, lineHeight = 20.sp)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            OutlinedButton(onClick = { minutes = (minutes - 15).coerceAtLeast(15) }) { Text("−15", fontSize = 16.sp) }
            Text(formatDuration(minutes * MIN_MS), color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            OutlinedButton(onClick = { minutes = (minutes + 15).coerceAtMost(8 * 60) }) { Text("+15", fontSize = 16.sp) }
        }
        Row(
            Modifier.fillMaxWidth().clickable { dnd = !dnd },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = dnd, onCheckedChange = { dnd = it })
            Column {
                Text("Do Not Disturb", color = Color.White, fontSize = 16.sp)
                Text("No notifications or calls until it ends. Alarms still ring.", color = MUTED, fontSize = 13.sp)
            }
        }
        if (dnd && !s.dndAccess) {
            Text("Unscroll needs Do Not Disturb access first. Switch it on, then come back.", color = ACCENT, fontSize = 14.sp)
            OutlinedButton(onClick = { ctx.openSettings(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS) }) {
                Text("Allow Do Not Disturb access")
            }
        }
        Button(
            onClick = { confirming = true },
            enabled = !dnd || s.dndAccess,
            modifier = Modifier.fillMaxWidth().height(50.dp),
        ) { Text("Start studying", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
    }

    if (confirming) {
        val until = System.currentTimeMillis() + minutes * MIN_MS
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text("Lock for ${formatDuration(minutes * MIN_MS)}?") },
            text = {
                Text(
                    "Instagram and TikTok stay locked until ${formatClock(until)}" +
                        (if (dnd) ", with Do Not Disturb on" else "") + ". You can't undo this.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    startStudy(ctx, System.currentTimeMillis() + minutes * MIN_MS, dnd)
                    confirming = false
                    onStarted()
                }) { Text("Start") }
            },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text("Not yet") } },
        )
    }
}

@Composable
private fun Panel(content: @Composable ColumnScope.() -> Unit) = Column(
    Modifier.fillMaxWidth().background(PANEL, RoundedCornerShape(20.dp)).padding(18.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
    content = content,
)

@Composable
private fun Label(text: String) = Text(text.uppercase(), color = MUTED, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp)

@Composable
private fun Step(n: Int, title: String, body: String, done: Boolean, onOpen: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            if (done) "✓  $title" else "$n.  $title",
            color = if (done) GOOD else Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
        )
        if (!done) {
            Text(body, color = MUTED, fontSize = 14.sp, lineHeight = 20.sp)
            Button(onClick = onOpen) { Text("Open settings") }
        }
    }
}

@Composable
private fun Rule(emoji: String, title: String, body: String) {
    Row(verticalAlignment = Alignment.Top) {
        Text(emoji, fontSize = 20.sp)
        Spacer(Modifier.width(12.dp))
        Column {
            Text(title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text(body, color = MUTED, fontSize = 14.sp, lineHeight = 20.sp)
        }
    }
}

private fun Context.openSettings(action: String, withPackage: Boolean = false) {
    val withData = Intent(action).apply { if (withPackage) data = Uri.parse("package:$packageName") }
    try {
        startActivity(withData)
    } catch (_: ActivityNotFoundException) {
        startActivity(Intent(action))
    }
}

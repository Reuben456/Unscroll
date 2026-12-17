package com.unscroll.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** The full-screen "you're locked out" page. There is deliberately no unlock or extend button. */
class BlockActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val reason = Reason.entries.getOrElse(intent.getIntExtra(EXTRA_REASON, 2)) { Reason.DAILY }
        val until = intent.getLongExtra(EXTRA_UNTIL, 0L)
        val app = intent.getStringExtra(EXTRA_APP) ?: "this app"
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = goHome()
        })
        setContent { UnscrollTheme { BlockScreen(reason, until, app, ::goHome) } }
    }

    private fun goHome() {
        startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    companion object {
        const val EXTRA_REASON = "reason"
        const val EXTRA_UNTIL = "until"
        const val EXTRA_APP = "app"
    }
}

@Composable
private fun BlockScreen(reason: Reason, until: Long, app: String, onClose: () -> Unit) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            now = System.currentTimeMillis()
        }
    }
    val morning = reason == Reason.MORNING
    val gradient = when (reason) {
        Reason.MORNING -> listOf(Color(0xFFFFD194), Color(0xFFFF8A65))
        Reason.NIGHT -> listOf(Color(0xFF0B0D22), Color(0xFF262A57))
        Reason.DAILY -> listOf(Color(0xFF14172F), Color(0xFF3A1F4B))
        Reason.STUDY -> listOf(Color(0xFF0F2A2A), Color(0xFF1F4B4A))
    }
    val ink = if (morning) Color(0xFF2A1408) else Color.White
    val left = until - now

    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(gradient))
            .systemBarsPadding()
            .padding(28.dp),
    ) {
        Column(Modifier.align(Alignment.Center).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            val (emoji, title, body) = when (reason) {
                Reason.MORNING -> Triple("☀️", "Good morning.\nGet out of bed.", "Your feed can wait. Do these first:")
                Reason.NIGHT -> Triple(
                    "🌙",
                    "That's your 30 minutes.",
                    "Instagram and TikTok are done for tonight. Put the phone down and go to sleep.",
                )
                Reason.DAILY -> Triple("⏳", "That's your hour of $app today.", "Go do something else.")
                Reason.STUDY -> Triple("📚", "Study time.", "You locked Instagram and TikTok so you can focus. Back to it.")
            }
            Text(emoji, fontSize = 56.sp)
            Text(title, color = ink, fontSize = 34.sp, lineHeight = 40.sp, fontWeight = FontWeight.Bold)
            Text(body, color = ink.copy(alpha = 0.8f), fontSize = 17.sp, lineHeight = 24.sp)
            if (morning) {
                listOf("Get out of bed", "Drink a glass of water", "Brush your teeth").forEach { ChecklistRow(it, ink) }
            }
            Spacer(Modifier.height(8.dp))
            val unlock = when {
                left <= 0 -> "Unlocked. You can open it again."
                reason == Reason.MORNING || reason == Reason.STUDY ->
                    "Instagram and TikTok unlock at ${formatClock(until)} (${formatDuration(left)} to go)."
                reason == Reason.NIGHT -> "Locked until morning."
                else -> "$app unlocks at midnight."
            }
            Text(unlock, color = ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        }
        Button(
            onClick = onClose,
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(54.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (morning) Color(0xFF2A1408) else Color.White,
                contentColor = if (morning) Color.White else Color(0xFF14172F),
            ),
        ) { Text("Close", fontSize = 17.sp, fontWeight = FontWeight.SemiBold) }
    }
}

@Composable
private fun ChecklistRow(label: String, ink: Color) {
    var done by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clickable { done = !done },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = done,
            onCheckedChange = { done = it },
            colors = CheckboxDefaults.colors(checkedColor = ink, uncheckedColor = ink, checkmarkColor = Color(0xFFFFB86B)),
        )
        Text(label, color = ink, fontSize = 19.sp)
    }
}

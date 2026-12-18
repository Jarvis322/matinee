package com.tcltv.sahne.system

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.tcltv.sahne.R
import com.tcltv.sahne.ui.Palette
import com.tcltv.sahne.ui.TintedIcon
import com.tcltv.sahne.ui.interStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The minute's notice before the sleep timer turns the TV off, shown over whatever is playing. Doing nothing lets
 * the TV sleep; OK keeps watching for another half hour.
 */
class SleepWarningActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val timer = SleepTimer.get(this)
        // Anything may start this window (it is reachable from adb); without a timer about to end it has nothing to say.
        val running = timer.running.value
        if (running == null || running.endsAt - System.currentTimeMillis() > SleepTimer.WARNING_MS + LATE_MARGIN_MS) {
            finish()
            return
        }
        setContent {
            val current by timer.running.collectAsStateWithLifecycle()
            val endsAt = current?.endsAt
            LaunchedEffect(endsAt) { if (endsAt == null) finish() }
            if (endsAt != null) {
                Warning(
                    endsAt = endsAt,
                    onExtend = {
                        lifecycleScope.launch(Dispatchers.IO) { timer.start(SleepTimer.EXTEND_MINUTES) }
                        finish()
                    },
                    onCancel = {
                        timer.cancel()
                        finish()
                    },
                    onTimeUp = ::finish,
                )
            }
        }
    }

    private companion object {
        const val LATE_MARGIN_MS = 30_000L
    }
}

@Composable
private fun Warning(endsAt: Long, onExtend: () -> Unit, onCancel: () -> Unit, onTimeUp: () -> Unit) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(endsAt) {
        while (true) {
            now = System.currentTimeMillis()
            if (now >= endsAt) {
                onTimeUp()
                break
            }
            delay(1_000L - now % 1_000L)
        }
    }
    val seconds = ((endsAt - now).coerceAtLeast(0L) + 999L) / 1_000L
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    Box(Modifier.fillMaxSize().padding(40.dp), contentAlignment = Alignment.TopEnd) {
        Column(
            Modifier
                .width(340.dp)
                .background(Palette.Background.copy(alpha = 0.94f), RoundedCornerShape(22.dp))
                .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(22.dp))
                .padding(20.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TintedIcon(R.drawable.ic_moon, 18.dp, Palette.Amber)
                Spacer(Modifier.width(10.dp))
                BasicText(stringResource(R.string.sleep_timer), style = interStyle(13.sp, 700, Palette.TextSecondary))
            }
            BasicText(
                stringResource(R.string.sleep_warning_title, "0:%02d".format(seconds.coerceAtMost(59L))),
                style = interStyle(20.sp, 800),
                modifier = Modifier.padding(top = 10.dp, bottom = 16.dp),
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                WarningButton(stringResource(R.string.sleep_warning_extend, SleepTimer.EXTEND_MINUTES), Modifier.focusRequester(first), onExtend)
                WarningButton(stringResource(R.string.sleep_warning_cancel), Modifier, onCancel)
            }
        }
    }
}

@Composable
private fun WarningButton(label: String, modifier: Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier
            .fillMaxWidth()
            .height(44.dp)
            .background(if (focused) Color.White else Color.White.copy(alpha = 0.08f), RoundedCornerShape(12.dp))
            .onFocusChanged { focused = it.isFocused }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        BasicText(label, maxLines = 1, style = interStyle(13.sp, 700, if (focused) Color.Black else Palette.TextPrimary))
    }
}

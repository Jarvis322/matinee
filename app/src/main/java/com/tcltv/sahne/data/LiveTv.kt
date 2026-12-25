package com.tcltv.sahne.data

import android.content.Context
import android.content.Intent
import android.media.tv.TvContract
import android.media.tv.TvInputInfo
import android.media.tv.TvInputManager
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/**
 * The TV's built-in tuner (antenna, cable or satellite), opened like the stock launcher's Live TV button.
 *
 * Only the shortcut is possible: from Android 12 the system shares a TV's channel list only with privileged apps such
 * as the stock launcher, so a third-party launcher can't list channels even with READ_EPG_DATA.
 */
data class LiveTvInput(
    val id: String,
    /** The TV's name for the tuner: the one the user gave it in the TV's own source menu when there is one. */
    val systemLabel: String,
    /** The name given in Matinee's Inputs settings. */
    val customName: String? = null,
) {
    val label: String get() = customName ?: systemLabel
}

class LiveTvCatalog(context: Context) {

    private val appContext = context.applicationContext
    private val tvInputManager = appContext.getSystemService(Context.TV_INPUT_SERVICE) as? TvInputManager

    val tuners: Flow<List<LiveTvInput>> = callbackFlow {
        val manager = tvInputManager
        if (manager == null) {
            trySend(emptyList())
            awaitClose { }
            return@callbackFlow
        }
        val callback = object : TvInputManager.TvInputCallback() {
            override fun onInputAdded(inputId: String) { trySend(loadTuners(manager)) }
            override fun onInputRemoved(inputId: String) { trySend(loadTuners(manager)) }
            override fun onInputUpdated(inputId: String) { trySend(loadTuners(manager)) }
        }
        trySend(loadTuners(manager))
        manager.registerCallback(callback, Handler(Looper.getMainLooper()))
        awaitClose { manager.unregisterCallback(callback) }
    }

    /**
     * Built-in tuners are hardware inputs, whose ids end in "/HW<n>" by the framework's own naming. App inputs of the
     * same type, such as preview players from video apps, are left out.
     */
    private fun loadTuners(manager: TvInputManager): List<LiveTvInput> =
        manager.tvInputList
            .filter { it.type == TvInputInfo.TYPE_TUNER && HARDWARE_ID.containsMatchIn(it.id) && it.parentId == null }
            .map { info ->
                val label = info.loadCustomLabel(appContext)?.toString()?.takeIf { it.isNotBlank() }
                    ?: info.loadLabel(appContext)?.toString().orEmpty()
                LiveTvInput(info.id, label)
            }

    /**
     * The standard passthrough URI, except on Philips: its player reads every URI it is sent as a channel and finds no
     * channel id in a tuner's passthrough URI, so it stops on "No signal". There its own Watch TV screen is opened.
     */
    fun tunerIntent(input: LiveTvInput): Intent {
        val philips = listOf(Intent(PHILIPS_WATCH_TV), Intent(Intent.ACTION_MAIN).setClassName(PHILIPS_PLAYER, "$PHILIPS_PLAYER.PlayTvActivity"))
            .firstOrNull { appContext.packageManager.resolveActivity(it, 0) != null }
        val intent = philips ?: Intent(Intent.ACTION_VIEW, TvContract.buildChannelUriForPassthroughInput(input.id))
        return intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private companion object {
        val HARDWARE_ID = Regex("/HW\\d+$")
        const val PHILIPS_PLAYER = "org.droidtv.playtv"
        const val PHILIPS_WATCH_TV = "org.droidtv.playtv.WATCH_TV"
    }
}

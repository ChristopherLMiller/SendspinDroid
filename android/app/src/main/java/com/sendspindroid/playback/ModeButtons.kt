package com.sendspindroid.playback

import android.content.Context
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.SessionCommand
import com.sendspindroid.R
import com.sendspindroid.sendspin.protocol.ControllerState

/**
 * The shuffle and repeat buttons of the media session, which Android Auto and
 * the media notification draw beside play, previous and next.
 *
 * The server owns both modes. A button shows the mode the server reports, and
 * is there only while the server takes the command a press would send.
 */
internal object ModeButtons {

    /** The order a press of the repeat button goes through. */
    private val REPEAT_CYCLE = listOf("off", "all", "one")

    private fun ControllerState.supports(command: String) =
        supportedCommands?.contains(command) == true

    /** What a press of shuffle asks for, or null if the server does not take it. */
    fun nextShuffle(state: ControllerState?): Boolean? {
        val next = state?.shuffle != true
        return next.takeIf { state?.supports(if (next) "shuffle" else "unshuffle") == true }
    }

    /** The next repeat mode the server takes, or null if there is no other. */
    fun nextRepeat(state: ControllerState?): String? {
        if (state == null) return null
        val current = REPEAT_CYCLE.indexOf(state.repeat).coerceAtLeast(0)
        return (1 until REPEAT_CYCLE.size)
            .map { REPEAT_CYCLE[(current + it) % REPEAT_CYCLE.size] }
            .firstOrNull { state.supports("repeat_$it") }
    }

    @OptIn(UnstableApi::class)
    fun build(context: Context, state: ControllerState?): List<CommandButton> = buildList {
        if (nextShuffle(state) != null) {
            val on = state?.shuffle == true
            add(
                button(
                    context,
                    if (on) CommandButton.ICON_SHUFFLE_ON else CommandButton.ICON_SHUFFLE_OFF,
                    if (on) R.string.shuffle_on else R.string.shuffle_off,
                    PlaybackService.COMMAND_TOGGLE_SHUFFLE,
                )
            )
        }
        if (nextRepeat(state) != null) {
            val (icon, name) = when (state?.repeat) {
                "all" -> CommandButton.ICON_REPEAT_ALL to R.string.repeat_all
                "one" -> CommandButton.ICON_REPEAT_ONE to R.string.repeat_one
                else -> CommandButton.ICON_REPEAT_OFF to R.string.repeat_off
            }
            add(button(context, icon, name, PlaybackService.COMMAND_CYCLE_REPEAT))
        }
    }

    // A session command, not a player one: only those reach Android Auto, as
    // custom actions. The overflow slot leaves previous and next where they are.
    @OptIn(UnstableApi::class)
    private fun button(context: Context, icon: Int, name: Int, action: String): CommandButton =
        CommandButton.Builder(icon)
            .setDisplayName(context.getString(name))
            .setSessionCommand(SessionCommand(action, Bundle.EMPTY))
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build()
}

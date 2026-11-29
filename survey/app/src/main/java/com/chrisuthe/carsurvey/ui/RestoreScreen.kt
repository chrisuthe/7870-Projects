package com.chrisuthe.carsurvey.ui

import com.chrisuthe.carsurvey.MainActivity
import com.chrisuthe.carsurvey.flow.Restore
import com.chrisuthe.carsurvey.flow.Words

/** Asks for the setting that the head unit had at first, until the head unit says so itself. */
internal class RestoreScreen(host: MainActivity) : PageScreen(host) {
    override fun page(): Page {
        val back = Restore.matches(flow.original, flow.live)
        return Page(
            if (back) "It is back as it was" else "Put your setting back",
            buildList {
                add(Para("At first: CAN setting ${flow.original ?: "not known"} (in your head unit's settings).", Style.STRONG))
                add(Para(Words.setting(flow.live), Style.STRONG))
                if (back) add(Para("Thank you. The head unit has the CAN setting back that you had at first in your head unit's settings."))
                else add(Para("Choose the CAN setting you wrote down or photographed in your head unit's settings, then come back here. The app sees by itself when it is back."))
            },
            buttons = if (back) emptyList() else listOf(btn("LATER") { flow.putBackLater() }),
            primary = listOf(
                if (back) primary("HOME") { flow.putBackLater() } else primary("I PUT IT BACK") { flow.saidSo() },
            ),
            status = Words.status(flow.state, null),
        )
    }
}

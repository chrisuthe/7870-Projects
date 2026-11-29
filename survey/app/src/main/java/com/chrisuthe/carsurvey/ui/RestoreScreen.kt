package com.chrisuthe.carsurvey.ui

import com.chrisuthe.carsurvey.MainActivity
import com.chrisuthe.carsurvey.flow.Restore
import com.chrisuthe.carsurvey.flow.Words

/** Asks for the setting that the head unit had at first, until the head unit says so itself. */
internal class RestoreScreen(host: MainActivity) : PageScreen(host) {
    override fun page(): Page {
        val id = flow.live
        val original = flow.original
        val back = Restore.matches(original, id)
        val export = flow.export.afterPutBack
        return Page(
            if (back) "It is back as it was" else "Put your setting back",
            buildList {
                addAll(warnings())
                if (original != null) add(Para("At first: CAN setting ${Words.id(original)} in your head unit's settings.", Style.STRONG))
                add(Para(Words.setting(id), Style.STRONG))
                when {
                    back -> add(Para("Thank you. The head unit has the CAN setting back that you had at first in your head unit's settings."))
                    original == null -> {
                        add(Para("The app does not know which one you had at first, so it cannot see whether it is back.", Style.WARN))
                        add(Para(Words.PUT_BACK))
                    }
                    else -> {
                        add(Para(Words.PUT_BACK))
                        add(Para("The app sees by itself when it is back."))
                    }
                }
            },
            primary = listOf(
                when {
                    !back -> primary("I PUT IT BACK") { flow.saidSo() }
                    export -> primary("GO ON TO EXPORT") { flow.goOnWithout() }
                    else -> primary("HOME") { flow.putBackLater() }
                },
            ),
            others = when {
                export -> listOfNotNull(btn("GO ON WITHOUT") { flow.goOnWithout() }.takeIf { !back }, btn("HOME") { flow.putBackLater() })
                back -> emptyList()
                else -> listOf(btn("LATER") { flow.putBackLater() })
            },
            status = Words.status(flow.state, null),
        )
    }
}

package com.chrisuthe.carsurvey.ui

import com.chrisuthe.carsurvey.MainActivity
import com.chrisuthe.carsurvey.flow.ExportFlow
import com.chrisuthe.carsurvey.flow.SavedFile
import com.chrisuthe.carsurvey.flow.VendorResult
import com.chrisuthe.carsurvey.flow.Words
import com.chrisuthe.carsurvey.flow.vendorTick

/** Everything in one file. While it is made there is nothing but CANCEL. */
internal class ExportScreen(host: MainActivity) : PageScreen(host) {
    private val export get() = flow.export

    override fun page(): Page {
        val home = btn("HOME") { export.leave() }
        val body = warnings() + said(export.page())
        return when (export.page) {
            ExportFlow.Page.LOOKING -> Page(TITLE, body, others = listOf(home))
            ExportFlow.Page.LIST -> Page(
                TITLE, body,
                ticks = export.contents?.offered.orEmpty().map { o -> Tick(Words.vendorTick(o), o.name in export.ticked, true) { export.tick(o.name) } },
                primary = listOf(primary("SAVE") { export.save() }), others = listOf(home),
            )
            ExportFlow.Page.WORKING -> Page(
                TITLE, body, primary = listOf(btn("CANCEL", if (export.work.stopped) Look.GREY else Look.PLAIN) { export.cancel() }), stayOn = true,
            )
            ExportFlow.Page.FAILED -> Page(TITLE, body, primary = listOf(primary("TRY AGAIN") { export.again() }), others = listOf(home))
            ExportFlow.Page.DONE -> Page(
                TITLE, body,
                list = (export.done?.vendor as? VendorResult.Saved)?.let { v ->
                    share("SHARE THE UNIT MAKER'S FILES", v.file) + copy("COPY THE UNIT MAKER'S FILES", v.file)
                }.orEmpty() + listOfNotNull(btn("TRY AGAIN") { export.again() }.takeIf { export.mayTryAgain }),
                primary = listOfNotNull(primary("SAVE AGAIN") { export.saveAgain() }.takeIf { export.gone.isNotEmpty() }) +
                    export.done?.main?.let { share("SHARE", it, if (export.gone.isEmpty()) Look.PRIMARY else Look.PLAIN) + copy("SAVE A COPY", it) }.orEmpty(),
                others = listOf(home),
            )
        }
    }

    private fun share(label: String, file: SavedFile, look: Look = Look.PLAIN) =
        listOf(btn(label, look) { export.share(file) { host.share(it) } }).filter { file.shareable && file !in export.gone }

    private fun copy(label: String, file: SavedFile) =
        listOf(btn(label) { export.copy(file) { host.choosePlace(it) } }).filter { host.canChoosePlace && file !in export.gone }

    private companion object {
        const val TITLE = "Export"
    }
}

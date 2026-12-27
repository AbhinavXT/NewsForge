package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.scan.AlertState
import java.io.File
import java.io.IOException

/**
 * What each scan alert remembers, one small file each. A file that does not read in full is no state,
 * so the alert starts again without ringing. An edited scan needs nothing here: its state carries a
 * fingerprint of what it matched.
 */
class ScanAlertStore(private val folder: File) {

    fun read(alert: ScanAlert): AlertState? = AlertState.decode(runCatching { file(alert).readText() }.getOrNull())

    /** Written aside and renamed into place; false when that failed. */
    fun write(alert: ScanAlert, state: AlertState): Boolean {
        var part: File? = null
        val done = try {
            folder.mkdirs()
            val to = File.createTempFile("alert", PART, folder).also { part = it }
            to.outputStream().use {
                it.write(state.encode().toByteArray())
                it.fd.sync()
            }
            to.renameTo(file(alert))
        } catch (_: IOException) {
            false
        }
        if (!done) part?.delete()
        return done
    }

    fun remove(alert: ScanAlert) {
        file(alert).delete()
    }

    /** Removes what belongs to no alert of [alerts], half files too. */
    fun keepOnly(alerts: List<ScanAlert>) {
        val names = alerts.mapTo(HashSet()) { file(it).name }
        folder.listFiles()?.filter { it.name !in names }?.forEach(File::delete)
    }

    private fun file(alert: ScanAlert) = File(folder, "${alert.ruleId.replace(Regex("[^A-Za-z0-9_-]"), "_")}@${alert.list.name}")

    private companion object {
        const val PART = ".part"
    }
}

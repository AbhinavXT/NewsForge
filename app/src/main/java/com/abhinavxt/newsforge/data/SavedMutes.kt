package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.backup.MuteBackup
import com.abhinavxt.newsforge.core.backup.MuteRecord
import com.abhinavxt.newsforge.core.backup.MuteSelection
import com.abhinavxt.newsforge.data.db.MuteDao
import com.abhinavxt.newsforge.data.db.MuteRuleEntity

/** What a restore added, how many it left out as too many, and the kinds it did not know. */
data class MuteRestore(val added: Int = 0, val leftOut: Int = 0, val unknownKinds: List<String> = emptyList())

/** The reader's mutes, for the backup file. */
class SavedMutes(
    private val muteDao: MuteDao,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun export(): String = MuteBackup.encode(
        muteDao.all().sortedBy { it.key }.map { MuteRecord(it.kind, it.value, it.addedAt) },
    )

    /**
     * Adds what is not here and changes nothing that is. One transaction, so a restore that
     * fails leaves the phone as it was.
     */
    suspend fun restore(raw: String): MuteRestore {
        val records = MuteBackup.decode(raw)
        var selection = MuteSelection()
        muteDao.inOneTransaction {
            selection = MuteBackup.select(records, muteDao.all().mapTo(HashSet()) { it.key })
            selection.missing.forEach { record ->
                val key = checkNotNull(MuteBackup.keyOf(record))
                muteDao.add(MuteRuleEntity(key, record.kind, record.value, record.addedAt.takeIf { it > 0 } ?: clock()))
            }
        }
        return MuteRestore(selection.missing.size, selection.leftOut, selection.unknownKinds)
    }
}

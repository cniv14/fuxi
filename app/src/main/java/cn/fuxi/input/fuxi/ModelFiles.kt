package cn.fuxi.input.fuxi

import java.io.File

/** Imports can reuse a deleted filename. Capture the revision before loading,
 * so a concurrent replacement never stamps old weights with a new revision. */
internal class ModelFiles {
    @Volatile var revision = Any()
        private set

    fun changed() { revision = Any() }

    fun remove(file: File, resetSelection: () -> Unit): Boolean {
        if (!file.isFile || !file.delete()) return false
        changed()
        resetSelection()
        return true
    }

    companion object {
        val predictors = ModelFiles()
        val ranking = ModelFiles()
    }
}

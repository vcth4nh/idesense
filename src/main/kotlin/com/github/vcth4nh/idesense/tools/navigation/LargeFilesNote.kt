package com.github.vcth4nh.idesense.tools.navigation

/**
 * The `notes` entry of ide_search_text for the files that the engine of Find in Files skips
 * because of their size (`FindUsagesProcessPresentation.getLargeFiles`).
 */
internal object LargeFilesNote {

    /** One sentence that names each path of [paths], sorted. Null when [paths] is empty. */
    fun build(paths: Collection<String>): String? {
        if (paths.isEmpty()) return null
        val files = paths.distinct().sorted()
        val subject = if (files.size == 1) {
            "1 file is larger than the file size limit of the IDE, so the search did not read it, and the list has no match from it"
        } else {
            "${files.size} files are larger than the file size limit of the IDE, so the search did not read them, and the list has no match from them"
        }
        return "$subject: ${files.joinToString(", ")}."
    }
}

package com.github.vcth4nh.idesense.tools.navigation

import junit.framework.TestCase

// The note of ide_search_text names each file that the search skipped because of its size.
class LargeFilesNoteUnitTest : TestCase() {

    fun testOneLargeFile() = assertEquals(
        "1 file is larger than the file size limit of the IDE, so the search did not read it, and the list " +
            "has no match from it: logs/big.log.",
        LargeFilesNote.build(listOf("logs/big.log"))
    )

    fun testThePathsAreSorted() = assertEquals(
        "2 files are larger than the file size limit of the IDE, so the search did not read them, and the " +
            "list has no match from them: a/dump.sql, b/big.log.",
        LargeFilesNote.build(listOf("b/big.log", "a/dump.sql"))
    )

    fun testNoLargeFileGivesNoNote() = assertNull(LargeFilesNote.build(emptyList()))
}

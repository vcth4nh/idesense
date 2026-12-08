package com.github.vcth4nh.idesense.testutil

import com.intellij.openapi.module.Module
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.VfsTestUtil
import java.nio.file.Files
import java.nio.file.Path

/**
 * Source roots on the disk below the project base path of a light test. A tool finds the file of
 * a position only on the local file system, and the files of a light fixture are in memory
 * (`temp://`). Call [removeAll] in `tearDown`: the light project lives on after the test.
 */
class DiskSourceRoots(private val module: Module) {

    private val roots = mutableListOf<VirtualFile>()

    private val basePath: Path get() = Path.of(module.project.basePath!!)

    /** Adds the empty folder [name] below the project base path as a source root, or a test source root. */
    fun add(name: String, isTest: Boolean = false): VirtualFile {
        val dir = basePath.resolve(name)
        FileUtil.delete(dir.toFile())
        Files.createDirectories(dir)
        val root = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(dir)!!
        PsiTestUtil.addSourceRoot(module, root, isTest)
        roots += root
        return root
    }

    /** Writes [text] to [path] below the project base path, and waits for the index. */
    fun write(path: String, text: String) {
        val file = basePath.resolve(path)
        Files.createDirectories(file.parent)
        Files.writeString(file, text)
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file)!!
        IndexingTestUtil.waitUntilIndexesAreReady(module.project)
    }

    fun removeAll() {
        for (root in roots) {
            PsiTestUtil.removeSourceRoot(module, root)
            VfsTestUtil.deleteFile(root)
        }
        roots.clear()
    }
}

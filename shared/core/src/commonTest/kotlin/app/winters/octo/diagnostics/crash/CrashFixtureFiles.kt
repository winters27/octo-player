package app.winters.octo.diagnostics.crash

import java.io.File
import java.security.MessageDigest

object CrashFixtureFiles {
    fun root(): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").isFile && File(dir, ".github/workflows").isDirectory && File(dir, "fixtures").isDirectory) return dir
            dir = dir.parentFile
        }
        error("the repository root (settings.gradle.kts, .github/workflows and fixtures) is not above ${System.getProperty("user.dir")}")
    }

    fun text(relative: String): String {
        val raw = File(root(), relative).readBytes().decodeToString().removePrefix("﻿")
        return raw.replace("\r\n", "\n")
    }

    fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    fun pin(relative: String): String = text("$relative.sha256").trim().substringBefore(' ')

    const val CASES = "fixtures/crash-issue/cases.json"
    const val HEADINGS = "fixtures/crash-issue/headings.json"
}

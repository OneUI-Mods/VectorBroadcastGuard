package net.ryuya_dev.vectorbroadcastguard

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LegalAssetsTest {
    private val root = listOf(File("."), File("..")).first { it.resolve("settings.gradle.kts").isFile }
    private val legal = root.resolve("app/src/main/assets/legal")

    @Test
    fun licenseFilesMatchOriginalBytes() {
        // AppBatteryTools の原本と照合し、本文の途中欠落や改行の変更も検出する。
        val hashes = mapOf(
            "APACHE-2.0.txt" to "cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30",
            "DEXKIT-2.3.1.txt" to "41d5f455fd3514b0f0ff15412a8b3252821d59981cc797a23ff817958b16bde3",
            "KOTLIN-2.5.0.txt" to "a6927dcb7f5e8fc82bae9c40a30d5b273b11ab1ea1c57281d99c83ce1c4c7c89",
            "LIBCXX-1.2.0.txt" to "539dd7aed86e8a4f12cbdd0e6c50c189c7d74847e4fecc64ce2c6ee3a01da38b",
            "PROJECT-MIT.txt" to "a7f6ff4d3a3e4145b02457b7ad2cddc8d4b7c63a45914f6a85d39bb4b34a8fe5",
        )
        val sha256 = MessageDigest.getInstance("SHA-256")
        for ((name, expected) in hashes) {
            val file = legal.resolve(name)
            assertTrue("$file がありません", file.isFile)
            assertEquals(name, expected, sha256.digest(file.readBytes()).toHexString())
        }
        assertArrayEquals(root.resolve("LICENSE").readBytes(), legal.resolve("PROJECT-MIT.txt").readBytes())
    }

    @Test
    fun licenseTextsIncludeRequiredTerms() {
        val apache = legal.resolve("APACHE-2.0.txt").readText()
        assertTrue(apache.contains("Version 2.0, January 2004"))
        assertTrue(apache.contains("END OF TERMS AND CONDITIONS"))

        val dexkit = legal.resolve("DEXKIT-2.3.1.txt").readText()
        assertTrue(dexkit.contains(apache))
        assertTrue(Regex("""GNU LESSER GENERAL PUBLIC LICENSE\s+Version 3, 29 June 2007""").containsMatchIn(dexkit))
        assertTrue(Regex("""GNU GENERAL PUBLIC LICENSE\s+Version 3, 29 June 2007""").containsMatchIn(dexkit))

        val libcxx = legal.resolve("LIBCXX-1.2.0.txt").readText()
        assertTrue(libcxx.contains("LLVM Exceptions to the Apache 2.0 License"))
        assertTrue(libcxx.contains("with the conditions of Sections 4(a), 4(b) and 4(d) of the License."))

        val kotlin = legal.resolve("KOTLIN-2.5.0.txt").readText()
        assertTrue(kotlin.contains(apache))
        assertTrue(kotlin.contains("Neither the name of JSR-310 nor the names of its contributors"))
        assertTrue(kotlin.contains("Boost Software License - Version 1.0"))

        val mit = legal.resolve("PROJECT-MIT.txt").readText()
        assertTrue(mit.contains("Copyright (c) 2026 ryuya0124"))
        assertTrue(mit.contains("Permission is hereby granted, free of charge"))
    }

    @Test
    fun bothNoticesIdentifyDependenciesAndTheirLicenseFiles() {
        val licenses = listOf(
            Triple("org.luckypray:dexkit:2.3.1", "LGPL-3.0 / Apache-2.0", "DEXKIT-2.3.1.txt"),
            Triple("dev.rikka.ndk.thirdparty:cxx:1.2.0", "Apache-2.0 WITH LLVM-exception", "LIBCXX-1.2.0.txt"),
            Triple("com.google.flatbuffers:flatbuffers-java:23.5.26", "Apache-2.0", "APACHE-2.0.txt"),
            Triple("io.github.libxposed:service:102.0.0", "Apache-2.0", "APACHE-2.0.txt"),
            Triple("io.github.libxposed:interface:102.0.0", "Apache-2.0", "APACHE-2.0.txt"),
            Triple("dev.ryuya.xposedkit:xposed-runtime-kit:0.2.2", "MIT", "PROJECT-MIT.txt"),
            Triple("org.jetbrains.kotlin:kotlin-stdlib:2.5.0", "Apache-2.0 / BSD-3-Clause / Boost-1.0", "KOTLIN-2.5.0.txt"),
            Triple("org.jetbrains:annotations:13.0", "Apache-2.0", "APACHE-2.0.txt"),
        )
        for (notice in listOf(legal.resolve("THIRD-PARTY-NOTICES.txt"), root.resolve("THIRD_PARTY_NOTICES.md"))) {
            assertTrue("$notice がありません", notice.isFile)
            val lines = notice.readLines()
            for ((artifact, license, name) in licenses) {
                val listed = lines.any { it.contains(artifact) && it.contains(license) && it.contains(name) }
                assertTrue("$notice に $artifact と $license と $name の対応がありません", listed)
            }
        }
    }
}

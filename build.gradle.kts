import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import java.util.zip.ZipFile

plugins {
    id("java")
    id("org.jetbrains.kotlin.jvm") version "1.9.22"
    id("org.jetbrains.intellij") version "1.17.3"
}

group = "com.github.zch.kangaroo"
version = "0.0.3-SNAPSHOT"

repositories {
    mavenCentral()
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
}

intellij {
    version.set("2023.3")
    type.set("IC") // IntelliJ Community
    // 这里先不声明 IdeaVim 作为内置插件依赖，避免找不到内置插件报错。
    // 在运行的沙箱 IDE 中，可以像正常 IDE 一样手动安装 IdeaVim 插件来配合测试。
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile> {
    kotlinOptions.jvmTarget = "17"
}

tasks.withType<JavaCompile> {
    sourceCompatibility = "17"
    targetCompatibility = "17"
}

tasks.patchPluginXml {
    sinceBuild.set("233")
    untilBuild.set("999.*")  // 取消上限，兼容到任意更新版本
}

// 沙箱 IDE 在 buildSearchableOptions 时可能崩溃（ConcurrentModificationException），禁用后 buildPlugin 可正常完成；设置页仍可用，仅不可在 Settings 里按关键字搜索
tasks.named("buildSearchableOptions") {
    enabled = false
}

// 确保 pluginIcon.svg 被打进主 JAR 的 META-INF
tasks.processResources {
    doLast {
        val metaInf = layout.buildDirectory.dir("resources/main/META-INF").get().asFile
        val icon = file("src/main/resources/META-INF/pluginIcon.svg")
        val darkIcon = file("src/main/resources/META-INF/pluginIcon_dark.svg")
        if (icon.exists()) {
            metaInf.mkdirs()
            icon.copyTo(metaInf.resolve("pluginIcon.svg"), overwrite = true)
        }
        if (darkIcon.exists()) {
            metaInf.mkdirs()
            darkIcon.copyTo(metaInf.resolve("pluginIcon_dark.svg"), overwrite = true)
        }
    }
}

// 安装 ZIP 时，部分 IDE 从「插件根目录/META-INF」读 Logo。在 prepareSandbox 后把 icon 拷到插件根 META-INF
tasks.named("prepareSandbox") {
    doLast {
        val sandbox = layout.buildDirectory.dir("idea-sandbox").get().asFile
        if (!sandbox.isDirectory) return@doLast
        val icon = file("src/main/resources/META-INF/pluginIcon.svg")
        val darkIcon = file("src/main/resources/META-INF/pluginIcon_dark.svg")
        if (!icon.exists()) return@doLast
        val pluginsDirs = listOf(sandbox.resolve("plugins")) +
            (sandbox.listFiles()?.filter { it.isDirectory }?.map { it.resolve("plugins") }?.filter { it.isDirectory } ?: emptyList())
        for (pluginsDir in pluginsDirs) {
            if (!pluginsDir.isDirectory) continue
            pluginsDir.listFiles()?.filter { it.isDirectory }?.forEach { pluginDir ->
                pluginDir.resolve("META-INF").mkdirs()
                icon.copyTo(pluginDir.resolve("META-INF/pluginIcon.svg"), overwrite = true)
                if (darkIcon.exists()) {
                    darkIcon.copyTo(pluginDir.resolve("META-INF/pluginIcon_dark.svg"), overwrite = true)
                }
            }
        }
    }
}

// buildPlugin 完成后：解压 ZIP → 把 pluginIcon.svg 放进插件根 META-INF 并打进主 JAR（IDE 从主 JAR 读 Logo）→ 再打 ZIP。
// 使用 finalizedBy 单独任务，避免 buildPlugin 为 UP-TO-DATE 时 doLast 不执行。
val patchPluginZipIcon by tasks.registering {
    outputs.upToDateWhen { false }
    doLast {
        val buildDir = layout.buildDirectory.get().asFile
        val icon = file("src/main/resources/META-INF/pluginIcon.svg")
        val darkIcon = file("src/main/resources/META-INF/pluginIcon_dark.svg")
        if (!icon.exists()) return@doLast
        val distDir = buildDir.resolve("distributions")
        val extractDir = buildDir.resolve("pluginIconPatch")
        distDir.listFiles()?.filter { it.extension.equals("zip", true) }?.forEach { zipFile ->
            if (extractDir.exists()) extractDir.deleteRecursively()
            extractDir.mkdirs()
            ant.withGroovyBuilder {
                "unzip"(
                    "src" to zipFile,
                    "dest" to extractDir
                )
            }
            extractDir.listFiles()?.filter { it.isDirectory }?.forEach { pluginRoot ->
                val metaInf = pluginRoot.resolve("META-INF")
                metaInf.mkdirs()
                icon.copyTo(metaInf.resolve("pluginIcon.svg"), overwrite = true)
                if (darkIcon.exists()) {
                    darkIcon.copyTo(metaInf.resolve("pluginIcon_dark.svg"), overwrite = true)
                }
                val libDir = pluginRoot.resolve("lib")
                if (libDir.isDirectory) {
                    val jars = libDir.listFiles()?.filter { it.extension.equals("jar", true) } ?: emptyList()
                    val mainJars = jars.filter { it.name.contains("kangaroo", ignoreCase = true) }
                    for (mainJar in mainJars) {
                        val proc = ProcessBuilder("jar", "uf", mainJar.absolutePath, "META-INF/pluginIcon.svg")
                            .directory(pluginRoot)
                            .redirectErrorStream(true)
                            .start()
                        val output = proc.inputStream.bufferedReader().readText()
                        if (proc.waitFor() != 0) {
                            throw GradleException("jar uf failed for ${mainJar.name}: $output")
                        }
                        if (darkIcon.exists()) {
                            val darkProc = ProcessBuilder("jar", "uf", mainJar.absolutePath, "META-INF/pluginIcon_dark.svg")
                                .directory(pluginRoot)
                                .redirectErrorStream(true)
                                .start()
                            val darkOutput = darkProc.inputStream.bufferedReader().readText()
                            if (darkProc.waitFor() != 0) {
                                throw GradleException("jar uf failed for ${mainJar.name}: $darkOutput")
                            }
                        }
                    }
                }
            }
            zipFile.delete()
            ant.withGroovyBuilder {
                "zip"(
                    "destfile" to zipFile.absolutePath,
                    "basedir" to extractDir
                )
            }
        }
        if (extractDir.exists()) extractDir.deleteRecursively()
    }
}

tasks.named("buildPlugin") {
    finalizedBy(patchPluginZipIcon)
}

val verifyPluginIconInZip by tasks.registering {
    dependsOn(patchPluginZipIcon)
    outputs.upToDateWhen { false }
    doLast {
        val distDir = layout.buildDirectory.get().asFile.resolve("distributions")
        val zips = distDir.listFiles()?.filter { it.extension.equals("zip", true) } ?: emptyList()
        if (zips.isEmpty()) {
            throw GradleException("No plugin zip found in ${distDir.absolutePath}")
        }
        zips.forEach { zipFile ->
            ZipFile(zipFile).use { outerZip ->
                val rootIconExists = outerZip.entries().asSequence()
                    .any { !it.isDirectory && it.name.endsWith("/META-INF/pluginIcon.svg") }
                if (!rootIconExists) {
                    throw GradleException("Missing root META-INF/pluginIcon.svg in ${zipFile.name}")
                }
                val rootDarkIconExists = outerZip.entries().asSequence()
                    .any { !it.isDirectory && it.name.endsWith("/META-INF/pluginIcon_dark.svg") }
                if (!rootDarkIconExists) {
                    throw GradleException("Missing root META-INF/pluginIcon_dark.svg in ${zipFile.name}")
                }

                val mainJarEntries = outerZip.entries().asSequence()
                    .filter { !it.isDirectory && it.name.endsWith(".jar") && it.name.contains("/lib/") }
                    .filter { entry ->
                        val jarFileName = entry.name.substringAfterLast('/')
                        jarFileName.contains("kangaroo", ignoreCase = true)
                    }
                    .toList()
                if (mainJarEntries.isEmpty()) {
                    throw GradleException("No main kangaroo jar found in ${zipFile.name}")
                }

                mainJarEntries.forEach { jarEntry ->
                    val jarBytes = outerZip.getInputStream(jarEntry).readBytes()
                    val jarIconExists = ZipInputStream(ByteArrayInputStream(jarBytes)).use { innerZip ->
                        generateSequence { innerZip.nextEntry }
                            .any { !it.isDirectory && it.name == "META-INF/pluginIcon.svg" }
                    }
                    if (!jarIconExists) {
                        throw GradleException("Missing META-INF/pluginIcon.svg in ${jarEntry.name} of ${zipFile.name}")
                    }
                    val jarDarkIconExists = ZipInputStream(ByteArrayInputStream(jarBytes)).use { innerZip ->
                        generateSequence { innerZip.nextEntry }
                            .any { !it.isDirectory && it.name == "META-INF/pluginIcon_dark.svg" }
                    }
                    if (!jarDarkIconExists) {
                        throw GradleException("Missing META-INF/pluginIcon_dark.svg in ${jarEntry.name} of ${zipFile.name}")
                    }
                }
            }
        }
    }
}
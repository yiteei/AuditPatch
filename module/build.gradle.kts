import com.android.build.api.artifact.SingleArtifact
import org.apache.tools.ant.filters.FixCrLfFilter
import org.apache.tools.ant.filters.ReplaceTokens
import java.security.MessageDigest

plugins {
    alias(libs.plugins.agp.app)
}

/** Also the soname: the CMake target is built as `lib$moduleId.so`. */
val moduleId = "auditpatch"
val moduleName = "Audit Patch"
val verName = "v1.1.3"

fun git(vararg args: String): String = providers.exec {
    commandLine("git", *args)
}.standardOutput.asText.get().trim()

// versionCode stays monotonic without a build counter or an extra property file.
val verCode = git("rev-list", "HEAD", "--count").toInt()
val commitHash = git("rev-parse", "--verify", "--short", "HEAD")

val abiToArch = mapOf(
    "arm64-v8a" to "arm64",
    "armeabi-v7a" to "arm",
    "x86" to "x86",
    "x86_64" to "x64"
)
val abiList = listOf("arm64-v8a", "x86_64")
val supportedAbis = abiList.joinToString(" ") { abi -> abiToArch.getValue(abi) }

android {
    namespace = "io.github.aviraxp.auditpatch"
    compileSdk {
        version = release(37) {
            // API 37 ships as the minor-versioned platform `android-37.0`.
            minorApiLevel = 0
        }
    }
    ndkVersion = "30.0.16248370"

    buildFeatures {
        prefab = true
    }

    defaultConfig {
        minSdk = 26
        ndk {
            abiFilters.addAll(abiList)
        }
        externalNativeBuild {
            cmake {
                cppFlags("-std=c++20")
                arguments(
                    "-DANDROID_STL=none",
                    "-DMODULE_NAME=$moduleId"
                )
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    externalNativeBuild {
        cmake {
            path("src/main/cpp/CMakeLists.txt")
        }
    }
}

/** Module scripts run under a POSIX shell on device, so they must not carry CRLF. */
fun CopySpec.withUnixLineEndings() {
    filter<FixCrLfFilter>("eol" to FixCrLfFilter.CrLf.newInstance("lf"))
}

fun File.sha256(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    forEachBlock(4096) { bytes, size -> digest.update(bytes, 0, size) }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

fun String.variantSuffix(): String = replaceFirstChar { it.uppercase() }

androidComponents.onVariants { variant ->
    val variantLowered = variant.name.lowercase()
    val variantCapped = variantLowered.variantSuffix()
    val buildTypeLowered = variant.buildType?.lowercase() ?: variantLowered

    // The APK carries exactly the stripped, shipped libraries; taking them from the
    // artifact API avoids depending on AGP's internal intermediates layout.
    val apkTrees = variant.artifacts.get(SingleArtifact.APK).map { dir ->
        dir.asFileTree.matching { include("*.apk") }.files.map(::zipTree)
    }

    val moduleDir = layout.buildDirectory.dir("outputs/module/$variantLowered")
    val zipFileName =
        "$moduleName-$verName-$verCode-$commitHash-$buildTypeLowered.zip".replace(' ', '-')

    val prepareModuleFiles = tasks.register<Sync>("prepareModuleFiles$variantCapped") {
        group = "module"
        dependsOn("assemble$variantCapped")
        into(moduleDir)

        from(rootProject.layout.projectDirectory.file("README.md"))
        from(layout.projectDirectory.dir("template")) {
            exclude("module.prop", "customize.sh", "post-fs-data.sh", "service.sh", "zn_modules.txt")
            withUnixLineEndings()
        }
        from(layout.projectDirectory.dir("template")) {
            include("module.prop", "zn_modules.txt")
            expand(
                "moduleId" to moduleId,
                "moduleName" to moduleName,
                "versionName" to "$verName ($verCode-$commitHash-$variantLowered)",
                "versionCode" to verCode
            )
        }
        from(layout.projectDirectory.dir("template")) {
            include("customize.sh", "post-fs-data.sh", "service.sh")
            filter<ReplaceTokens>(
                "tokens" to mapOf(
                    "DEBUG" to if (buildTypeLowered == "debug") "true" else "false",
                    "SONAME" to moduleId,
                    "SUPPORTED_ABIS" to supportedAbis
                )
            )
            withUnixLineEndings()
        }
        abiList.forEach { abi ->
            from(apkTrees) {
                include("lib/$abi/*.so")
            }
        }
        eachFile {
            val segments = path.split("/")
            if (segments.size == 3 && segments[0] == "lib") {
                // The module layout uses short arch names (arm64), not ABI names.
                relativePath = RelativePath(true, "lib", abiToArch.getValue(segments[1]), segments[2])
            }
        }

        doLast {
            fileTree(moduleDir).visit {
                if (isDirectory) return@visit
                file(file.path + ".sha256").writeText(file.sha256())
            }
        }
    }

    val zipModule = tasks.register<Zip>("zip$variantCapped") {
        group = "module"
        dependsOn(prepareModuleFiles)
        archiveFileName = zipFileName
        destinationDirectory = layout.projectDirectory.dir("release")
        from(moduleDir)
    }

    val archivePath = zipModule.flatMap { it.archiveFile }

    val pushModule = tasks.register<Exec>("push$variantCapped") {
        group = "module"
        dependsOn(zipModule)
        doFirst {
            commandLine("adb", "push", archivePath.get().asFile.absolutePath, "/data/local/tmp")
        }
    }

    val installKsu = tasks.register<Exec>("installKsu$variantCapped") {
        group = "module"
        dependsOn(pushModule)
        doFirst {
            commandLine(
                "adb", "shell", "su", "-c",
                "/data/adb/ksud module install /data/local/tmp/${archivePath.get().asFile.name}"
            )
        }
    }

    val installMagisk = tasks.register<Exec>("installMagisk$variantCapped") {
        group = "module"
        dependsOn(pushModule)
        doFirst {
            commandLine(
                "adb", "shell", "su", "-M", "-c",
                "magisk --install-module /data/local/tmp/${archivePath.get().asFile.name}"
            )
        }
    }

    tasks.register<Exec>("installKsuAndReboot$variantCapped") {
        group = "module"
        dependsOn(installKsu)
        commandLine("adb", "reboot")
    }

    tasks.register<Exec>("installMagiskAndReboot$variantCapped") {
        group = "module"
        dependsOn(installMagisk)
        commandLine("adb", "reboot")
    }
}

dependencies {
    implementation(libs.cxx)
}

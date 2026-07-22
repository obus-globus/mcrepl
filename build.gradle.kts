import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import org.gradle.api.tasks.bundling.ZipEntryCompression

plugins {
    java
    id("com.gradleup.shadow") version "8.3.8"
}

group = "dev.mcrepl"
version = "0.2.0"

repositories {
    mavenCentral()
    maven("https://maven.fabricmc.net/")
}

dependencyLocking {
    lockAllConfigurations()
}

val loaderStubs by sourceSets.creating
val hookBridge by sourceSets.creating
val universalFrontend by sourceSets.creating
val testTarget by sourceSets.creating
val testSnippet by sourceSets.creating

sourceSets.main {
    compileClasspath += loaderStubs.output + universalFrontend.output
}

dependencies {
    implementation("org.ow2.asm:asm:9.9.1")
    implementation("org.ow2.asm:asm-commons:9.9.1")
    implementation("org.tukaani:xz:1.9")
    compileOnly("net.fabricmc:sponge-mixin:0.16.3+mixin.0.8.7")
}

sourceSets.named("testTarget") {
    compileClasspath += sourceSets.main.get().output + universalFrontend.output + configurations.runtimeClasspath.get()
    runtimeClasspath += output + compileClasspath + hookBridge.output + universalFrontend.output
}

tasks.named("compileJava") {
    dependsOn(tasks.named("compileLoaderStubsJava"), tasks.named("compileUniversalFrontendJava"))
}

tasks.named("compileTestTargetJava") {
    dependsOn(tasks.named("compileJava"), tasks.named("hookBridgeClasses"),
        tasks.named("universalFrontendClasses"))
}

val hookBridgeJar by tasks.registering(Jar::class) {
    dependsOn(tasks.named("hookBridgeClasses"))
    archiveFileName.set("hook-bridge.jar")
    destinationDirectory.set(layout.buildDirectory.dir("bridge"))
    from(hookBridge.output)
}

val classVersionUpgradeProbeAgentJar by tasks.registering(Jar::class) {
    dependsOn(tasks.named("compileTestTargetJava"))
    archiveFileName.set("class-version-upgrade-probe-agent.jar")
    destinationDirectory.set(layout.buildDirectory.dir("probe"))
    from(testTarget.output) {
        include("dev/mcrepl/universal/ClassVersionUpgradeProbe*.class")
    }
    manifest {
        attributes(
            "Manifest-Version" to "1.0",
            "Premain-Class" to "dev.mcrepl.universal.ClassVersionUpgradeProbe",
            "Can-Retransform-Classes" to "true"
        )
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    if (name == "compileUniversalFrontendJava") {
        sourceCompatibility = "8"
        targetCompatibility = "8"
    } else {
        options.release.set(8)
    }
    options.compilerArgs.addAll(listOf("-Xlint:all,-options"))
}

tasks.withType<Jar>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

tasks.jar {
    archiveFileName.set("mcrepl-plain.jar")
    manifest {
        attributes(
            "Manifest-Version" to "1.0",
            "Implementation-Title" to "mcREPL",
            "Implementation-Version" to project.version,
            "Main-Class" to "dev.mcrepl.universal.Main",
            "Premain-Class" to "dev.mcrepl.universal.Bootstrap",
            "Agent-Class" to "dev.mcrepl.universal.Bootstrap",
            "Can-Redefine-Classes" to "true",
            "Can-Retransform-Classes" to "true",
            "FMLModType" to "MOD",
            "MixinConfigs" to "mcrepl.mixins.json"
        )
    }
}

tasks.shadowJar {
    dependsOn(hookBridgeJar)
    archiveFileName.set("mcrepl-shadow.jar")
    archiveClassifier.set("")
    exclude("META-INF/versions/**")
    exclude("module-info.class")
    relocate("org.objectweb.asm", "dev.mcrepl.universal.internal.asm")
    relocate("org.tukaani.xz", "dev.mcrepl.universal.internal.xz")
    from(universalFrontend.output)
    manifest.inheritFrom(tasks.jar.get().manifest)
}

val configureUniversalArtifact: Jar.() -> Unit = {
    dependsOn(tasks.shadowJar, hookBridgeJar)
    manifest.from(tasks.jar.get().manifest)
    from(tasks.shadowJar.flatMap { it.archiveFile }.map { zipTree(it) }) {
        exclude("META-INF/MANIFEST.MF")
        exclude("META-INF/mcrepl/licenses/**")
        exclude("META-INF/mcrepl/jattach/LICENSE.txt")
        exclude("META-INF/mcrepl/jattach/NOTICE.txt")
    }
    from(hookBridgeJar.flatMap { it.archiveFile }) {
        into("META-INF/mcrepl")
        rename { "hook-bridge.jar" }
    }
}

val universalJar by tasks.registering(Jar::class) {
    configureUniversalArtifact(this)
    archiveFileName.set("mcrepl.jar")
    entryCompression = ZipEntryCompression.DEFLATED
}

val universalStoredJar by tasks.registering(Jar::class) {
    configureUniversalArtifact(this)
    archiveFileName.set("mcrepl-stored.jar")
    entryCompression = ZipEntryCompression.STORED
}

val verifyUniversalJar by tasks.registering {
    dependsOn(universalJar, universalStoredJar)
    group = "verification"
    description = "Checks both universal JAR encodings, Java 8 bytecode, and excluded loader stubs."

    doLast {
        val jarFile = universalJar.get().archiveFile.get().asFile
        val storedJarFile = universalStoredJar.get().archiveFile.get().asFile
        ZipFile(jarFile).use { zip ->
            val nativeHashes = mapOf(
                "jattach-linux-x64" to "a08cb795a1e8d11ea6c2dd6adf8c9edead9a7c3bbca07681dad79cc3eaec0ef4",
                "jattach-linux-arm64" to "a2b015914a1e7db4387884d68e5970e2473aea26e3309153644ce2d66a046293",
                "jattach-macos" to "e0a397ab291954d4aa1b980a3ffa78a6792c59bb1bd3b7ed43a55966801bfdd9",
                "jattach-windows-x64.exe" to "0a2358700b1294fdd7f3db23b28e4d9e5577025d694c3abf851bed9d73c9c1b1"
            )
            nativeHashes.forEach { (name, expected) ->
                val entry = zip.getEntry("META-INF/mcrepl/jattach/$name")
                check(entry != null) { "bundled native attach resource is missing: $name" }
                val digest = MessageDigest.getInstance("SHA-256")
                    .digest(zip.getInputStream(entry).use { it.readBytes() })
                    .joinToString("") { "%02x".format(it.toInt() and 0xff) }
                check(digest == expected) { "$name SHA-256 is $digest, expected $expected" }
            }
            check(zip.getEntry("META-INF/mcrepl/jattach/PROVENANCE.md") != null) {
                "jattach provenance is missing"
            }
            listOf(
                "META-INF/mcrepl/jattach/LICENSE.txt",
                "META-INF/mcrepl/jattach/NOTICE.txt",
                "META-INF/mcrepl/licenses/MCREPL-LICENSE.txt",
                "META-INF/mcrepl/licenses/ASM-LICENSE.txt"
            ).forEach { name ->
                check(zip.getEntry(name) == null) { "external license material leaked into JAR: $name" }
            }
            check(zip.getEntry("dev/mcrepl/universal/internal/xz/LZMAInputStream.class") != null) {
                "relocated XZ decoder is missing"
            }
            check(zip.getEntry("META-INF/neoforge.mods.toml") != null) {
                "NeoForge mod metadata is missing"
            }
            check(zip.getEntry("pack.mcmeta") != null) {
                "Forge resource-pack metadata is missing"
            }
            check(zip.getEntry("dev/mcrepl/universal/loader/NeoForgeEntrypoint.class") != null) {
                "NeoForge javafml entrypoint is missing"
            }
            val forbidden = listOf(
                "net/fabricmc/api/ModInitializer.class",
                "cpw/mods/fml/common/Mod.class",
                "net/minecraftforge/fml/common/Mod.class",
                "cpw/mods/fml/common/eventhandler/SubscribeEvent.class",
                "cpw/mods/fml/common/gameevent/TickEvent.class",
                "net/minecraftforge/fml/common/eventhandler/SubscribeEvent.class",
                "net/minecraftforge/fml/common/gameevent/TickEvent.class",
                "net/minecraftforge/eventbus/api/SubscribeEvent.class",
                "net/minecraftforge/event/TickEvent.class",
                "net/neoforged/fml/common/Mod.class",
                "net/neoforged/bus/api/SubscribeEvent.class",
                "net/neoforged/neoforge/event/TickEvent.class",
                "net/neoforged/neoforge/event/tick/ServerTickEvent.class",
                "net/neoforged/neoforge/client/event/ClientTickEvent.class",
                "dev/mcrepl/universal/hook/HookBridge.class",
                "org/tukaani/xz/LZMAInputStream.class",
                "META-INF/versions/9/module-info.class",
                "module-info.class"
            )
            forbidden.forEach { name ->
                check(zip.getEntry(name) == null) { "forbidden class leaked into outer JAR: $name" }
            }
            val bridgeEntry = zip.getEntry("META-INF/mcrepl/hook-bridge.jar")
            check(bridgeEntry != null) {
                "bootstrap hook bridge payload is missing"
            }
            ZipInputStream(zip.getInputStream(bridgeEntry)).use { nested ->
                var bridgeClassFound = false
                while (true) {
                    val entry = nested.nextEntry ?: break
                    if (!entry.name.endsWith(".class")) continue
                    val header = ByteArray(8)
                    var offset = 0
                    while (offset < header.size) {
                        val read = nested.read(header, offset, header.size - offset)
                        check(read >= 0) { "short nested class header: ${entry.name}" }
                        offset += read
                    }
                    val major = ((header[6].toInt() and 0xff) shl 8) or (header[7].toInt() and 0xff)
                    check(major <= 52) { "${entry.name} has class major $major; bridge JAR must be Java 8 (52)" }
                    if (entry.name == "dev/mcrepl/universal/hook/HookBridge.class") bridgeClassFound = true
                }
                check(bridgeClassFound) { "nested hook bridge class is missing" }
            }

            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (!entry.name.endsWith(".class")) continue
                zip.getInputStream(entry).use { input ->
                    val header = ByteArray(8)
                    var offset = 0
                    while (offset < header.size) {
                        val read = input.read(header, offset, header.size - offset)
                        check(read >= 0) { "short class header: ${entry.name}" }
                        offset += read
                    }
                    val major = ((header[6].toInt() and 0xff) shl 8) or (header[7].toInt() and 0xff)
                    check(major <= 52) { "${entry.name} has class major $major; outer JAR must be Java 8 (52)" }
                }
            }

            ZipFile(storedJarFile).use { stored ->
                val normalEntries = zip.entries().asSequence().associateBy { it.name }
                val storedEntries = stored.entries().asSequence().associateBy { it.name }
                check(normalEntries.keys == storedEntries.keys) {
                    "compressed and stored universal JAR entry sets differ"
                }
                normalEntries.forEach { (name, normalEntry) ->
                    val storedEntry = storedEntries.getValue(name)
                    check(storedEntry.method == ZipEntry.STORED) {
                        "$name is not STORED in ${storedJarFile.name}"
                    }
                    if (!normalEntry.isDirectory) {
                        check(normalEntry.method == ZipEntry.DEFLATED) {
                            "$name is not DEFLATED in ${jarFile.name}"
                        }
                    }
                    val normalBytes = zip.getInputStream(normalEntry).use { it.readBytes() }
                    val storedBytes = stored.getInputStream(storedEntry).use { it.readBytes() }
                    check(normalBytes.contentEquals(storedBytes)) {
                        "compressed and stored universal JAR contents differ for $name"
                    }
                }
            }
        }
    }
}

tasks.assemble {
    dependsOn(verifyUniversalJar)
}

tasks.register<JavaExec>("inspectUniversalJar") {
    dependsOn(universalJar)
    group = "verification"
    classpath(universalJar.get().archiveFile)
    mainClass.set("dev.mcrepl.universal.Main")
    args("inspect")
}

tasks.register<JavaExec>("verifyGateDTransform") {
    dependsOn(tasks.named("compileTestTargetJava"))
    group = "verification"
    classpath = sourceSets["testTarget"].runtimeClasspath
    mainClass.set("dev.mcrepl.universal.GateDTransformFixture")
}

tasks.register<JavaExec>("verifyHookCatalog") {
    dependsOn(tasks.named("compileTestTargetJava"))
    group = "verification"
    classpath = sourceSets["testTarget"].runtimeClasspath
    mainClass.set("dev.mcrepl.universal.HookCatalogFixture")
}

tasks.register<JavaExec>("inventoryHookCatalog") {
    dependsOn(tasks.named("compileTestTargetJava"))
    group = "verification"
    description = "Inventories exact server hook evidence from arbitrary official Minecraft JARs."
    classpath = sourceSets["testTarget"].runtimeClasspath
    mainClass.set("dev.mcrepl.universal.HookInventory")
    doFirst {
        val inventory = project.findProperty("hookInventory")?.toString()
            ?: throw GradleException("Pass -PhookInventory=label=path,label=path")
        val output = layout.buildDirectory.file("reports/hook-inventory.json").get().asFile
        args = listOf(output.absolutePath) + inventory.split(',').filter { it.isNotBlank() }
    }
}

tasks.register<JavaExec>("inventoryClientHookCatalog") {
    dependsOn(tasks.named("compileTestTargetJava"))
    group = "verification"
    description = "Inventories mapped client-tick hook evidence from official Minecraft JARs."
    classpath = sourceSets["testTarget"].runtimeClasspath
    mainClass.set("dev.mcrepl.universal.ClientHookInventory")
    doFirst {
        val input = project.findProperty("clientHookInventoryInput")?.toString()
            ?: throw GradleException("Pass -PclientHookInventoryInput=<input.json>")
        val output = layout.buildDirectory.file("reports/client-hook-inventory.json").get().asFile
        args = listOf(input, output.absolutePath)
    }
}

tasks.register<JavaExec>("discoverLegacyClientHooks") {
    dependsOn(tasks.named("compileTestTargetJava"))
    group = "verification"
    description = "Discovers launcher-reachable old Vanilla client loop shapes."
    classpath = sourceSets["testTarget"].runtimeClasspath
    mainClass.set("dev.mcrepl.universal.LegacyClientDiscovery")
    doFirst {
        val inventory = project.findProperty("legacyClientDiscovery")?.toString()
            ?: throw GradleException("Pass -PlegacyClientDiscovery=label=path,label=path")
        val output = layout.buildDirectory.file("reports/legacy-client-discovery.json").get().asFile
        args = listOf(output.absolutePath) + inventory.split(',').filter { it.isNotBlank() }
    }
}

tasks.register<JavaExec>("verifyInjectorUiDiscovery") {
    dependsOn(tasks.named("compileTestTargetJava"))
    group = "verification"
    classpath = sourceSets["testTarget"].runtimeClasspath
    mainClass.set("dev.mcrepl.universal.InjectorUiDiscoveryFixture")
}

tasks.register<JavaExec>("verifySourcePreparation") {
    dependsOn(tasks.named("compileTestTargetJava"))
    group = "verification"
    classpath = sourceSets["testTarget"].runtimeClasspath
    mainClass.set("dev.mcrepl.universal.SourcePreparationFixture")
    args(layout.projectDirectory.file("src/testSnippet/java/spike/RuntimeSourceSnippet.java").asFile.absolutePath)
}

tasks.register<JavaExec>("verifyUniversalSource") {
    dependsOn(tasks.named("compileTestTargetJava"))
    group = "verification"
    classpath = sourceSets["testTarget"].runtimeClasspath
    mainClass.set("dev.mcrepl.universal.UniversalSourceFixture")
}

tasks.register<JavaExec>("verifyUniversalBundle") {
    dependsOn(tasks.named("compileTestTargetJava"))
    group = "verification"
    classpath = sourceSets["testTarget"].runtimeClasspath
    mainClass.set("dev.mcrepl.universal.UniversalBundleFixture")
}

tasks.register<JavaExec>("verifyMixinSelectorRemapper") {
    dependsOn(tasks.named("compileTestTargetJava"))
    group = "verification"
    classpath = sourceSets["testTarget"].runtimeClasspath
    mainClass.set("dev.mcrepl.universal.MixinSelectorRemapperFixture")
}

tasks.register<JavaExec>("verifyLateMixinFrames") {
    dependsOn(tasks.named("compileTestTargetJava"))
    group = "verification"
    classpath = sourceSets["testTarget"].runtimeClasspath
    mainClass.set("dev.mcrepl.universal.LateMixinFrameFixture")
}

tasks.register<JavaExec>("verifyClassVersionUpgrade") {
    dependsOn(classVersionUpgradeProbeAgentJar)
    group = "verification"
    description = "Proves on a Java 8 VM that retransformation may promote class major 50 to 51 for indy."
    classpath = sourceSets["testTarget"].runtimeClasspath
    mainClass.set("dev.mcrepl.universal.ClassVersionUpgradeProbe")
    javaLauncher.set(javaToolchains.launcherFor {
        languageVersion.set(JavaLanguageVersion.of(8))
    })
    doFirst {
        jvmArgs("-javaagent:${classVersionUpgradeProbeAgentJar.get().archiveFile.get().asFile.absolutePath}")
    }
}

tasks.register<JavaExec>("inventoryClassApi") {
    dependsOn(tasks.named("compileTestTargetJava"))
    group = "help"
    classpath = sourceSets["testTarget"].runtimeClasspath
    mainClass.set("dev.mcrepl.universal.ClassApiInventory")
    val supplied = providers.gradleProperty("apiArgs").orNull
    if (supplied != null) args(supplied.split(','))
}

tasks.register<JavaExec>("verifyReleaseCatalog") {
    dependsOn(tasks.named("compileTestTargetJava"))
    group = "verification"
    classpath = sourceSets["testTarget"].runtimeClasspath
    mainClass.set("dev.mcrepl.universal.ReleaseCatalogFixture")
}

tasks.register<JavaExec>("verifyAttachedTargetSnapshot") {
    dependsOn(tasks.named("compileTestTargetJava"))
    group = "verification"
    classpath = sourceSets["testTarget"].runtimeClasspath
    mainClass.set("dev.mcrepl.universal.AttachedTargetSnapshotFixture")
    args(layout.buildDirectory.dir("fixtures").get().asFile.absolutePath)
}

tasks.register<JavaExec>("verifyTargetIdentity") {
    dependsOn(tasks.named("compileTestTargetJava"))
    group = "verification"
    classpath = sourceSets["testTarget"].runtimeClasspath
    mainClass.set("dev.mcrepl.universal.TargetIdentityFixture")
}

tasks.register<JavaExec>("verifyRuntimeDetector") {
    dependsOn(tasks.named("compileTestTargetJava"))
    group = "verification"
    classpath = sourceSets["testTarget"].runtimeClasspath
    mainClass.set("dev.mcrepl.universal.RuntimeDetectorFixture")
}

tasks.register<JavaExec>("verifyNameMappings") {
    dependsOn(tasks.named("compileTestTargetJava"))
    group = "verification"
    classpath = sourceSets["testTarget"].runtimeClasspath
    mainClass.set("dev.mcrepl.universal.NameMappingsFixture")
}

tasks.register<JavaExec>("verifyMappingCatalog") {
    dependsOn(tasks.named("compileTestTargetJava"))
    group = "verification"
    classpath = sourceSets["testTarget"].runtimeClasspath
    mainClass.set("dev.mcrepl.universal.MappingCatalogFixture")
}

tasks.register<JavaExec>("verifyMappingGraph") {
    dependsOn(tasks.named("compileTestTargetJava"))
    group = "verification"
    classpath = sourceSets["testTarget"].runtimeClasspath
    mainClass.set("dev.mcrepl.universal.MappingGraphFixture")
}

tasks.register<JavaExec>("verifyCliHelp") {
    dependsOn(tasks.named("compileTestTargetJava"))
    group = "verification"
    classpath = sourceSets["testTarget"].runtimeClasspath
    mainClass.set("dev.mcrepl.universal.CliHelpFixture")
}

tasks.register<JavaExec>("verifyMojangProvider") {
    dependsOn(tasks.named("compileTestTargetJava"))
    group = "verification"
    description = "Opt-in live proof of Mojang metadata, hashes, mappings, and named compile-JAR generation."
    classpath = sourceSets["testTarget"].runtimeClasspath
    mainClass.set("dev.mcrepl.universal.MojangProviderFixture")
    args(project.findProperty("mcreplTestCache")?.toString()
        ?: layout.buildDirectory.dir("test-mojang-cache").get().asFile.absolutePath)
}

tasks.register<JavaExec>("verifyFabricProvider") {
    dependsOn(tasks.named("compileTestTargetJava"))
    group = "verification"
    description = "Opt-in live proof of exact Fabric Tiny/official provider pipelines and cache reuse."
    classpath = sourceSets["testTarget"].runtimeClasspath
    mainClass.set("dev.mcrepl.universal.FabricProviderFixture")
    args(project.findProperty("mcreplTestCache")?.toString()
        ?: layout.buildDirectory.dir("test-mojang-cache").get().asFile.absolutePath)
}

tasks.register<JavaExec>("verifyLegacyFabricProvider") {
    dependsOn(tasks.named("compileTestTargetJava"))
    group = "verification"
    description = "Proves fail-closed Legacy Fabric provider identity and catalog boundaries offline."
    classpath = sourceSets["testTarget"].runtimeClasspath
    mainClass.set("dev.mcrepl.universal.LegacyFabricProviderFixture")
    args(layout.buildDirectory.dir("test-legacy-fabric-validation-cache").get().asFile.absolutePath)
}

tasks.register<JavaExec>("verifyNeoForgeProvider") {
    dependsOn(tasks.named("compileTestTargetJava"))
    group = "verification"
    description = "Proves fail-closed NeoForge provider identity and namespace boundaries offline."
    classpath = sourceSets["testTarget"].runtimeClasspath
    mainClass.set("dev.mcrepl.universal.NeoForgeProviderFixture")
    args(layout.buildDirectory.dir("test-neoforge-validation-cache").get().asFile.absolutePath)
}

tasks.register<JavaExec>("verifyForgeProvider") {
    dependsOn(tasks.named("compileTestTargetJava"))
    group = "verification"
    description = "Opt-in live proof of exact Forge mapped-source profiles and cache reuse."
    classpath = sourceSets["testTarget"].runtimeClasspath
    mainClass.set("dev.mcrepl.universal.ForgeProviderFixture")
    args(project.findProperty("mcreplTestCache")?.toString()
        ?: layout.buildDirectory.dir("test-mojang-cache").get().asFile.absolutePath)
}

tasks.register<JavaExec>("verifyVanillaMcpProvider") {
    dependsOn(tasks.named("compileTestTargetJava"))
    group = "verification"
    description = "Opt-in live proof of exact old-Vanilla MCP pipelines and cache reuse."
    classpath = sourceSets["testTarget"].runtimeClasspath
    mainClass.set("dev.mcrepl.universal.VanillaMcpProviderFixture")
    args(project.findProperty("mcreplTestCache")?.toString()
        ?: layout.buildDirectory.dir("test-mojang-cache").get().asFile.absolutePath)
}

tasks.register<JavaExec>("verifyVanillaFeatherProvider") {
    dependsOn(tasks.named("compileTestTargetJava"))
    group = "verification"
    description = "Opt-in live proof of exact old-Vanilla Feather/Calamus pipelines and cache reuse."
    classpath = sourceSets["testTarget"].runtimeClasspath
    mainClass.set("dev.mcrepl.universal.VanillaFeatherProviderFixture")
    args(project.findProperty("mcreplTestCache")?.toString()
        ?: layout.buildDirectory.dir("test-mojang-cache").get().asFile.absolutePath)
}

tasks.register<JavaExec>("verifyArtifactCache") {
    dependsOn(tasks.named("compileTestTargetJava"))
    group = "verification"
    classpath = sourceSets["testTarget"].runtimeClasspath
    mainClass.set("dev.mcrepl.universal.ArtifactCacheFixture")
}

tasks.register<JavaExec>("verifyExplicitDiscovery") {
    dependsOn(tasks.named("compileTestTargetJava"))
    group = "verification"
    classpath = sourceSets["testTarget"].runtimeClasspath
    mainClass.set("dev.mcrepl.universal.DiscoveryFixture")
}

tasks.register<JavaExec>("verifyAttachBackends") {
    dependsOn(tasks.named("compileTestTargetJava"), universalJar)
    group = "verification"
    classpath = sourceSets["testTarget"].runtimeClasspath
    mainClass.set("dev.mcrepl.universal.AttachBackendFixture")
}

tasks.register("prepareMcRepl") {
    dependsOn(universalJar, tasks.named("compileTestTargetJava"), tasks.named("compileTestSnippetJava"),
        verifyUniversalJar, tasks.named("verifyGateDTransform"), tasks.named("verifyHookCatalog"),
        tasks.named("verifyInjectorUiDiscovery"), tasks.named("verifyExplicitDiscovery"),
        tasks.named("verifyAttachBackends"), tasks.named("verifySourcePreparation"),
        tasks.named("verifyUniversalSource"),
        tasks.named("verifyUniversalBundle"),
        tasks.named("verifyMixinSelectorRemapper"),
        tasks.named("verifyLateMixinFrames"),
        tasks.named("verifyAttachedTargetSnapshot"),
        tasks.named("verifyTargetIdentity"), tasks.named("verifyRuntimeDetector"),
        tasks.named("verifyNameMappings"),
        tasks.named("verifyMappingCatalog"), tasks.named("verifyMappingGraph"),
        tasks.named("verifyCliHelp"),
        tasks.named("verifyArtifactCache"), tasks.named("verifyLegacyFabricProvider"),
        tasks.named("verifyNeoForgeProvider"))
    group = "verification"
}

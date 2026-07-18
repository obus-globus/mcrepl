# mcREPL

mcREPL is a single Java 8-compatible JAR that can run as a Fabric or Forge mod, a startup Java
agent, a late-attached Java agent, a CLI, or a graphical injector. It targets Vanilla, Fabric, and
Forge runtimes from the legacy Java 8 era through the current 26.2 generation without bundling a
Minecraft mapping set or emulating a loader API.

The JAR provides authenticated loopback execution, raw-class submission, and independent
`exec-client` and `exec-server` synchronized execution modes. Instrumentation activations select an
exact runtime tick shape and apply a method-body-only transformation through a bootstrap-visible,
JDK-only bridge. Mod-only Fabric uses loader-provided Mixin, while mod-only Forge uses its native tick
event bus. Submitted code targets the real game namespace and class loader directly.

## Build and run

```powershell
.\gradlew.bat clean prepareMcRepl inspectUniversalJar
java -jar build\libs\mcrepl.jar
```

Running without arguments opens the graphical injector. It lists live JVMs, prioritizes likely
Minecraft processes—including Prism Launcher and MultiMC launches—and loads the same JAR through
dynamic attach. Explicit commands remain available:

```text
java -jar mcrepl.jar attach <pid>
java -jar mcrepl.jar info <pid>
java -jar mcrepl.jar exec <pid> <class-file> <binary-name> [method]
java -jar mcrepl.jar exec-client <pid> <class-file> <binary-name> [method]
java -jar mcrepl.jar exec-server <pid> <class-file> <binary-name> [method]
java -jar mcrepl.jar stop <pid>
```

The promoted CLI can also compile and submit a Java source file, including its sibling and nested
classes:

```text
java -jar mcrepl.jar run <pid> Example.java --source-namespace=runtime --mode=server-main
java -jar mcrepl.jar prepare <pid> Example.java --source-namespace=runtime --out=example-classes.jar
java -jar mcrepl.jar run <pid> Example.java --source-namespace=mojmap --minecraft=1.20.1 --mode=server-main
java -jar mcrepl.jar run <vanilla-1.12.2-pid> Example.java --source-namespace=mcp --minecraft=1.12.2 --mode=server-main
java -jar mcrepl.jar run <fabric-pid> Example.java --source-namespace=mojmap --mode=server-main
java -jar mcrepl.jar run <fabric-1.21.4-pid> Example.java --source-namespace=yarn --mode=server-main
java -jar mcrepl.jar run <legacy-fabric-pid> Example.java --source-namespace=yarn --mode=server-main
java -jar mcrepl.jar run <forge-1.7.10-pid> Example.java --source-namespace=mcp --mode=server-main
java -jar mcrepl.jar mappings status
java -jar mcrepl.jar mappings status --minecraft=1.12.2 --loader=vanilla
java -jar mcrepl.jar help run
java -jar mcrepl.jar exec-server --help
```

Every command supports command-specific help through `help <command>` or `<command> --help` (`-h`
also works). `help mappings status` documents the mapping catalog filters.

`mappings status` is read-only. Without filters it prints the provider-owned pinned catalog and the
dynamic Vanilla policy as JSON. Twenty-one pre-Mojmap Vanilla releases have local exact MCP catalog
entries; other exact Vanilla filters resolve only official manifest/version metadata, report
client/server availability and live-certification state, and do not download the game JAR. It
accepts `--cache`, `--offline`, and `--refresh`.

`runtime` source uses the target's native namespace and requires game/mod dependencies through
`--classpath=<paths>`. The first friendly-name provider accepts any exact Vanilla version in the
official manifest that publishes the requested side's Mojmap mappings, plus named 26.1+ identity
distributions. Six dedicated-server boundaries from 1.14.4 through 26.2 are live-certified; the
three newest profiles also have client/integrated-server proof. It resolves official Mojang metadata
and ProGuard mappings, verifies upstream SHA-1 plus local SHA-256, selects the side-correct game
artifact and libraries, builds a content-keyed Mojmap compile JAR, and remaps resulting classes into obfuscated
runtimes. The named 26.2 artifacts use an explicit identity profile without a redundant generated
JAR. An integrated server continues to use the client distribution's compile artifact while
execution independently selects the client or server lane. Twenty-one of the 32 stable releases
before Mojmap availability have exact pinned MCP profiles: 15 reuse authenticated Forge/MCP mapping
bundles without introducing Forge runtime code, while six use loader-neutral MCP/MCPConfig SRG
archives. The provider generates side-correct MCP and SRG intermediates, then remaps submissions
MCP→SRG→the verified Mojang-obfuscated runtime. Four dedicated-server releases currently pass live
late attach and offline replay; all 21 provider profiles materialize and replay offline. The 1.7.10
client path also validates the official library overlay. The remaining 11 old releases fail closed
instead of selecting a neighboring mapping. Every one of the 47 Fabric combinations in the generated target inventory has an
exact Mojmap profile: 1.14 through 1.21.11 use checksum-pinned official-to-Intermediary Tiny v1
artifacts, while named 26.1+ distributions use the loader-reported official/Mojmap identity path.
Fabric 1.21.4 additionally pins Yarn `1.21.4+build.8`, generates a side-correct Yarn compile JAR
through Tiny v2, and remaps Yarn submissions back to Intermediary. The provider deliberately exposes
Minecraft classes only; Fabric API, loader-development artifacts, target mods, and access wideners
are not yet automatic compile dependencies. There is no fabricated Yarn profile for 26.2: its
friendly default remains Mojmap. Every one of the 16 Legacy Fabric combinations in
the generated release inventory, from 1.7.10 through 1.13.2, has an exact checksum-pinned Legacy
Yarn/Intermediary profile. The provider generates named compile JARs from each authenticated target
Intermediary artifact and remaps submissions directly back to Intermediary.

Every one of the 54 Forge combinations in the generated target inventory has an exact profile for
its selected Loader build. The 15 historical releases through 1.14.3 compile MCP source and cover
classic SRG, compressed SRG, and TSRG1 with checksum-pinned stable MCP names. Versions 1.14.4 through
1.16.5 compile Mojmap through TSRG1, 1.17.1 through 1.21.11 use official TSRG2, and named 26.1+
distributions use an explicit Mojmap identity plan. Every Forge artifact, userdev-declared
MCPConfig, and name overlay is checksum-pinned. This covers the core Minecraft ABI; compile inputs
are explicitly reported as unpatched, so Forge-added Minecraft members are not yet claimed.

NeoForge has its own javafml entrypoint and metadata, runtime/side/version detection, and mod-only
tick adapters for the original 1.20.2-1.20.4 event layout and the current split server/client tick
events. All 13 generated NeoForge targets have exact Loader profiles. Mojmap source uses identity on
the 12 named-runtime releases and an authenticated Mojmap→official→TSRG2 plan on the historical
Forge-namespace 1.20.1 release. Live server execution passes that 1.20.1 release, the original
1.20.2 event layout, and the modern 1.21.4 layout.
Historical 1.20.1 is identified as NeoForge through its platform-owned compatibility resource while
continuing to use the event API it actually exposes.

The artifact cache defaults to the platform user cache and can be changed with `--cache=<directory>`
or `-Dmcrepl.cache=<directory>`. `--offline` forbids downloads and `--refresh` refreshes provider
references. Minecraft artifacts, mappings, and generated named JARs are cached locally and are not
distributed inside mcREPL. Source compilation requires a JDK or `--javac=<path>`; attachment and
raw-class execution remain JRE-capable. See the reviewed
[`MAPPED_SOURCE_CLI_SPEC.md`](MAPPED_SOURCE_CLI_SPEC.md) and current
[`MAPPED_SOURCE_CLI_RESULTS.md`](MAPPED_SOURCE_CLI_RESULTS.md).

The injector does not require a JDK. It uses the JDK Attach API reflectively when available and
appropriate, otherwise it extracts the current platform's bundled, checksum-pinned jattach 2.2
binary. This supports plain JRE launchers and cross-Java attachment without relaunching through the
target runtime. It still respects HotSpot's normal attach permissions and cannot override an
explicitly disabled attach mechanism. Discovery records are stored under the per-user temporary
`mcrepl` directory; the CLI can still read records written by pre-promotion spike builds.

Each attach rotates the bearer token and supplies an explicit discovery path to the target, so
injector and game may use different `java.io.tmpdir` values. Discovery updates use owner-only POSIX
permissions or Windows ACLs and atomic replacement. Set `-Dmcrepl.jattach.dir=<executable-path>` on
the injector when the system temporary filesystem is mounted `noexec`; native attach is bounded to
30 seconds.

Synchronized work is cancellable only while queued. If its timeout expires after Minecraft's thread
has begun executing it, the response is HTTP 504 with `executionState=running-result-unknown`; the
code may still be running and must not be blindly retried. Transport and snippet executors are
separate, so stuck asynchronous snippets do not consume the authenticated status/stop workers.
`stop` removes the transformer, retransforms the target, verifies that the mcREPL bridge call is
absent, and returns its restoration ledger before closing the endpoint.

## Verification

Run the fast plain-JVM late-attach, premain, transformer, catalog, and UI regression:

```powershell
.\scripts\run-local-agent-test.ps1
```

Run the focused exact-version/loader/namespace boundary matrix, which also compiles and executes a
multi-class source submission in every real game:

```powershell
.\scripts\run-target-identity-matrix.ps1 `
  -Java8 C:\path\to\jdk8 -Java17 C:\path\to\jdk17 `
  -Java21 C:\path\to\jdk21 -Java25 C:\path\to\jdk25
```

Run the six-version Vanilla server mapped-source matrix:

```powershell
.\scripts\run-mojmap-server-test.ps1 `
  -Java8 C:\path\to\jdk8 -Java17 C:\path\to\jdk17 -Java21 C:\path\to\jdk21 `
  -Java25 C:\path\to\jdk25 -CliJava C:\path\to\current-jdk
```

Run mapped MCP source against all 21 exact old-Vanilla profiles (use `-MinecraftVersion` for a
focused subset):

```powershell
.\scripts\run-vanilla-mcp-server-matrix.ps1 `
  -Java8 C:\path\to\jdk8 -Java25 C:\path\to\current-jdk
```

Run the corresponding obfuscated client plus dynamically loaded integrated-server proof:

```powershell
.\scripts\setup-vanilla-client.ps1 -Version 1.21.4 -IncludeAssets
.\scripts\run-mojmap-client-test.ps1 -Version 1.20.1 `
  -Java17 C:\path\to\jdk17 -CliJava C:\path\to\current-jdk
.\scripts\run-mojmap-client-test.ps1 -Version 1.21.4 `
  -Java21 C:\path\to\jdk21 -CliJava C:\path\to\current-jdk
.\scripts\setup-fabric-client.ps1 -Version 1.21.4 -LoaderVersion 0.17.2
.\scripts\run-mojmap-client-test.ps1 -Version 1.21.4 -Fabric `
  -Java21 C:\path\to\jdk21 -CliJava C:\path\to\current-jdk
.\scripts\run-vanilla-client-test.ps1 -Activation agent-only `
  -Java C:\path\to\jdk25 -CliJava C:\path\to\current-jdk
```

Run the focused plain-JRE and cross-Java native attach matrix:

```powershell
.\scripts\run-jre-attach-test.ps1 `
  -Java8 C:\path\to\jdk8 -Java25 C:\path\to\jdk25
```

The matrix covers JRE 8→JRE 8, JRE 8→Java 25, JDK 25→JRE 8, and JDK 25→JDK 25. The first case
deliberately runs both injector and target with the Java 8 `jre` executable, where `tools.jar` is not
on the injector classpath. See [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md) for the bundled
jattach provenance and license.

Run mapped Legacy Yarn source against every generated Legacy Fabric release with online plus
offline cache verification (use `-MinecraftVersion` to select a subset):

```powershell
.\scripts\run-legacy-mapped-server-matrix.ps1 `
  -Java8 C:\path\to\jdk8 -Java25 C:\path\to\jdk25
```

Run Mojmap source against every generated modern Fabric release (use `-MinecraftVersion` for a
focused subset):

```powershell
.\scripts\run-fabric-mapped-server-matrix.ps1 `
  -Java8 C:\path\to\jdk8 -Java17 C:\path\to\jdk17 `
  -Java21 C:\path\to\jdk21 -Java25 C:\path\to\jdk25
```

Run Mojmap source against every generated NeoForge release:

```powershell
.\scripts\run-neoforge-mapped-server-matrix.ps1 `
  -Java17 C:\path\to\jdk17 -Java21 C:\path\to\jdk21 -Java25 C:\path\to\jdk25
```

Cross-check pinned mapping profiles against the authoritative loader target inventory:

```powershell
.\scripts\verify-mapping-target-coverage.ps1 -Java C:\path\to\current-jdk
```

Fabric, Legacy Fabric, Forge, and NeoForge are required complete by default. The report also makes
Vanilla's remaining static-profile gaps explicit instead of treating transition witnesses as full
coverage; Vanilla additionally has a metadata-driven Mojmap provider for mapped releases.

Run mapped source against every exact generated Forge target (use `-MinecraftVersion` for a focused
subset). The report lists any catalog row that lacks an exact current-Loader profile rather than
silently omitting it:

```powershell
.\scripts\run-forge-mapped-server-matrix.ps1 `
  -Java8 C:\path\to\jdk8 -Java17 C:\path\to\jdk17 `
  -Java21 C:\path\to\jdk21 -Java25 C:\path\to\jdk25
```

Run synchronized execution once on every provisioned server runtime:

```powershell
.\scripts\run-gate-d-server-matrix.ps1 `
  -Java8 C:\path\to\jdk8 -Java17 C:\path\to\jdk17 `
  -Java21 C:\path\to\jdk21 -Java25 C:\path\to\jdk25
```

Run mod-only synchronized execution without Instrumentation on every Fabric/Forge server profile:

```powershell
.\scripts\run-mod-only-server-matrix.ps1 `
  -Java8 C:\path\to\jdk8 -Java17 C:\path\to\jdk17 `
  -Java21 C:\path\to\jdk21 -Java25 C:\path\to\jdk25
```

The compatibility anchors are transition witnesses, not a support allowlist. Vanilla dedicated-server
hook discovery is checked against every official stable release from 1.7.10 onward. Loader discovery
is driven by the generated target inventory; static mapped-source coverage is complete for the
generated Fabric, Legacy Fabric, Forge, and NeoForge sets and is still expanding for old Vanilla.
The focused Legacy Fabric
all-activation matrix is:

```powershell
.\scripts\run-legacy-fabric-server-matrix.ps1 `
  -Java8 C:\path\to\jdk8 -Java25 C:\path\to\jdk25
```

The focused old-Vanilla late-attach/premain matrix is:

```powershell
.\scripts\run-old-vanilla-server-matrix.ps1 `
  -Java8 C:\path\to\jdk8 -Java17 C:\path\to\jdk17 `
  -Java21 C:\path\to\jdk21 -Java25 C:\path\to\jdk25
```

The complete activation regression remains:

```powershell
.\scripts\run-server-matrix.ps1 `
  -Java8 C:\path\to\jdk8 -Java17 C:\path\to\jdk17 `
  -Java21 C:\path\to\jdk21 -Java25 C:\path\to\jdk25
```

Run late-attach and premain server-main execution over every stable Vanilla release (or pass an
explicit `-MinecraftVersion` subset while developing a new structural family):

```powershell
.\scripts\run-vanilla-release-matrix.ps1 `
  -Java8 C:\path\to\jdk8 -Java17 C:\path\to\jdk17 `
  -Java21 C:\path\to\jdk21 -Java25 C:\path\to\jdk25
```

Audit official Vanilla server JARs against the exact hook catalog without launching them:

```powershell
.\scripts\inventory-vanilla-hooks.ps1
```

The default inventory derives every stable release from Mojang's manifest down through 1.7.10,
verifies Mojang checksums, handles modern nested server bundles, and fails unless every release
matches exactly one hook plan. It writes `build/reports/hook-inventory.json`.

Generate the complete target combination matrix from authoritative loader metadata:

```powershell
.\scripts\resolve-target-matrix.ps1
```

This records Vanilla for every stable release, Fabric or Legacy Fabric where its metadata publishes
the game version, Forge where a promoted/Maven build exists, and NeoForge where an exact Maven line
exists. The current report contains 205 combinations: 75 Vanilla, 47 Fabric, 16 Legacy Fabric,
54 Forge, and 13 NeoForge.

Provision and execute the generated loader combinations rather than a hand-maintained anchor list:

```powershell
.\scripts\run-loader-release-matrix.ps1 `
  -Java8 C:\path\to\jdk8 -Java17 C:\path\to\jdk17 `
  -Java21 C:\path\to\jdk21 -Java25 C:\path\to\jdk25
```

By default this runs mod-only, late-agent, and startup-agent execution for every one of the 130
loader targets. `-Loader`, `-MinecraftVersion`, and `-Activation` select focused subsets. The shared
provisioner resolves exact loader artifacts from the generated report and emits normalized launch
metadata for Fabric, Legacy Fabric, legacy/plain/modern Forge, and both NeoForge coordinate eras.
`-PlanOnly -SkipTargetRefresh` emits the complete 390-row plan without provisioning or launching.
The complete live run is available through this driver but has not yet been recorded.

For the owned Vanilla client and integrated server:

```powershell
.\scripts\setup-vanilla-client.ps1 -IncludeAssets
.\scripts\run-vanilla-client-test.ps1 -Activation agent-only
.\scripts\run-vanilla-client-test.ps1 -Activation premain-only
```

See [`GATE_D_RESULTS.md`](GATE_D_RESULTS.md) for current synchronization evidence,
[`SPIKE_RESULTS.md`](SPIKE_RESULTS.md) for the historical feasibility matrix, and
[`UNIVERSAL_MCREPL_SPEC.md`](UNIVERSAL_MCREPL_SPEC.md) for architecture and scope.

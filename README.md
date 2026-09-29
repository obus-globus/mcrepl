# mcREPL

mcREPL is a single Java 8-compatible JAR that can run as a Fabric or Forge mod, a startup Java
agent, a late-attached Java agent, a CLI, or a graphical injector. It targets Vanilla, Fabric,
Forge, and NeoForge runtimes from the legacy Java 8 era through the current 26.3 generation without
bundling a Minecraft mapping set or emulating a loader API.

The JAR provides authenticated loopback execution, raw-class submission, independent `exec-client`
and `exec-server` synchronized execution modes, and reversible post-load Mixin-style hooks.
Instrumentation activations select exact runtime shapes and apply method-body-only transformations
through a bootstrap-visible, JDK-only bridge. Mod-only Fabric uses loader-provided Mixin for its tick
adapter, while mod-only Forge uses its native tick event bus; a submitted hook REPL automatically
upgrades either mod-only endpoint through the Java agent. Submitted code targets the real game
namespace and class loader directly.

Minecraft 26.3 is included for Vanilla, Fabric, Forge (representative build 66.0.8), and
NeoForge (26.3.0.34-beta). Both client and dedicated-server targets use Mojmap identity
names and Java 25. Late attachment and startup/mod activation passed the
[26.3 server verification](docs/MINECRAFT_26_3.md); client compilation and hook-bytecode
checks passed, while live-client certification remains unchanged.
The official [26.3 release](https://www.minecraft.net/en-us/article/minecraft-java-edition-26-3),
[Fabric update](https://www.fabricmc.net/2026/09/15/263.html),
[Forge builds](https://files.minecraftforge.net/net/minecraftforge/forge/index_26.3.html), and
[NeoForge metadata](https://maven.neoforged.net/releases/net/neoforged/neoforge/maven-metadata.xml)
provide the release coordinates. Existing caches automatically refresh Mojang's manifest when
an online lookup cannot find the requested version; offline lookups remain offline.

Run `./gradlew.bat verifyMinecraft263` for actual client/server artifact and offline-cache
verification across all four loaders. For example source coverage, run
`java -jar build/libs/mcrepl.jar check repls/Fullbright.java --minecraft=26.3`
(and likewise `EnableFlight.java` and `PlayerESP.java`).

## Build and run

```powershell
.\gradlew.bat clean prepareMcRepl inspectUniversalJar
java -jar build\libs\mcrepl.jar
```

The build emits two purpose-specific artifacts:

- `build/libs/mcrepl.jar` uses normal per-entry DEFLATE for direct CLI, mod, and agent use.
- `build/libs/mcrepl-stored.jar` is conservatively R8-tree-shaken and keeps every surviving ZIP
  entry uncompressed so an executable wrapper can compress the complete JAR as one stream and
  inflate it directly to a valid agent JAR. It is neither optimized nor name-obfuscated.

Assembly verifies the wrapper JAR's retained entrypoints and resources, known dead-library removal,
Java 8 bytecode, all-`STORED` encoding, manifest launch, and CLI startup on Java 8.

Running without arguments opens the graphical injector. It lists live JVMs, prioritizes likely
Minecraft processes—including Prism Launcher and MultiMC launches—and loads the same JAR through
dynamic attach. The selected instance also shows its resident REPLs with per-entry uninstall
buttons. Drop one or more `.mcrepl` bundles or `.java` sources anywhere on the window to attach when
needed and process them in order. A new identity installs, a changed payload of the same identity
updates through a serialized replacement, and dropping the identical installed payload toggles it off.
Preparation failures preserve the old installation; if the new `run` fails after the old installation
has been removed, the old installation is not restored. If no instance is
available yet, the drop stays queued while the window waits; when several instances are available,
it waits for an explicit selection. Dropped Java source requires a compiler in the GUI's Java
runtime, while precompiled bundles remain JRE-safe. Explicit commands remain available:

```text
java -jar mcrepl.jar candidates
java -jar mcrepl.jar candidates --all
java -jar mcrepl.jar attach <pid>
java -jar mcrepl.jar attach '*'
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
java -jar mcrepl.jar prepare <pid> Example.java --source-namespace=runtime --out=example-submission.zip
java -jar mcrepl.jar run <pid> Example.java --source-namespace=mojmap --minecraft=1.20.1 --mode=server-main
java -jar mcrepl.jar run <vanilla-1.12.2-pid> Example.java --source-namespace=mcp --minecraft=1.12.2 --mode=server-main
java -jar mcrepl.jar run <vanilla-1.10.1-pid> Example.java --source-namespace=feather --minecraft=1.10.1 --mode=server-main
java -jar mcrepl.jar run <fabric-pid> Example.java --source-namespace=mojmap --mode=server-main
java -jar mcrepl.jar run <fabric-1.21.4-pid> Example.java --source-namespace=yarn --mode=server-main
java -jar mcrepl.jar run <legacy-fabric-pid> Example.java --source-namespace=yarn --mode=server-main
java -jar mcrepl.jar run <forge-1.7.10-pid> Example.java --source-namespace=mcp --mode=server-main
java -jar mcrepl.jar check UniversalExample.java
java -jar mcrepl.jar check UniversalExample.java --minecraft=1.21.4
java -jar mcrepl.jar build UniversalExample.java
java -jar mcrepl.jar run <pid> UniversalExample.mcrepl --mode=server-main
java -jar mcrepl.jar mappings status
java -jar mcrepl.jar mappings status --minecraft=1.12.2 --loader=vanilla
java -jar mcrepl.jar help run
java -jar mcrepl.jar exec-server --help
```

Bundle execution waits up to 30 seconds when an attached JVM is recognizably still starting.
Provisional identities such as `1.21.3/vanilla/unknown` are never cached or used for variant
selection; a timeout reports the stable `target-not-ready` marker and the last observed identity.

An entry file is still the whole project for a small REPL. For a larger one, the same command
automatically discovers Java sidecars below `<entry-name>/src/` and opaque resources below
`<entry-name>/resources/`:

```text
FastRenderer.java
FastRenderer/src/dev/example/ChunkRenderer.java
FastRenderer/resources/assets/fast_renderer/shaders/chunk.glsl
```

There is no descriptor or alternate project mode. The entry file alone owns `@ReplTarget` and
`@SourceMapping`; `@Ver` may specialize declarations in every Java file. Source/resource paths and
bytes form the deterministic source hash. Symlinks, unsafe/case-colliding paths, and unbounded
payloads are rejected. Resources are available through the retained submission class loader
(`getResource`, `getResources`, and `getResourceAsStream`); carrying one does not itself register it
with Minecraft's resource manager.
Running an annotated entry `.java` directly against an attached instance specializes the entire
graph for that instance and uses its selected source mapping automatically. An explicit conflicting
`--source-namespace` or `--minecraft` is rejected.

`candidates` is the CLI form of the graphical injector's filtered process view: it lists JVMs
classified as likely Minecraft plus processes where mcREPL is already active. `candidates --all`
matches the UI's **All JVMs** view. Every command whose first argument is a PID also accepts
`+`; it resolves only when the filtered view contains exactly one candidate and otherwise fails with
an explicit zero-match or ambiguity error.

Managed REPL lifecycle has three explicit verbs: `run` turns a source or bundle on, `uninstall`
turns it off, and `toggle` inverts its resident state. `run` remains create-only and `--replace`
remains the deliberate update operation. Both `uninstall` and `toggle` accept the same `.java` or
`.mcrepl` path used by `run`; `uninstall` also retains direct entry-class identities. Toggling an
installed artifact reads only its entry identity and performs no compilation, remapping, or
upload. `installed <pid|+>` returns the resident identities and lifecycle states as JSON:

```text
java -jar mcrepl.jar toggle <pid|+> repls/PlayerESP.mcrepl --mode=client-main
java -jar mcrepl.jar installed <pid|+>
java -jar mcrepl.jar uninstall <pid|+> repls/PlayerESP.mcrepl
```

[`repls/EnableFlight.java`](repls/EnableFlight.java) is a complete client-side universal REPL. It
uses typed Minecraft calls and exact mapping/API branches across every catalogued Vanilla, Fabric,
Legacy Fabric, Forge, and NeoForge client target from 1.7.10 through 26.3:

```text
java -jar mcrepl.jar check repls/EnableFlight.java
java -jar mcrepl.jar build repls/EnableFlight.java
java -jar mcrepl.jar run <pid> repls/EnableFlight.mcrepl --mode=client-main
```

It changes only the local allow-flight ability and sends no packet. The server remains authoritative
and a later abilities sync can clear the change.

[`repls/PlayerESP.java`](repls/PlayerESP.java) demonstrates persistent post-load hooks. It uses one
source file and typed API branches to draw player AABBs across the same complete client catalog.
The default `run` is create-only, so re-running it reports an installed-identity conflict. Use
`toggle <pid|+> repls/PlayerESP.mcrepl` for click-like inversion,
`uninstall <pid|+> repls/PlayerESP.mcrepl` to remove it, or `run ... --replace` for a
server-serialized generation replacement.
`stop` also removes it and verifies restoration. The
1.21.11+/26.3 branch uses Vanilla's always-on-top gizmos, while classic releases use an immediate
always-on-top line pass. Intermediate releases retain Vanilla's line format, shaders, and batching
but use a no-depth render state/pipeline, so every branch remains visible through terrain:

```text
java -jar mcrepl.jar check repls/PlayerESP.java --minecraft=1.21.4
java -jar mcrepl.jar build repls/PlayerESP.java
java -jar mcrepl.jar run <pid> repls/PlayerESP.mcrepl --mode=client-main
java -jar mcrepl.jar installed <pid>
java -jar mcrepl.jar uninstall <pid> PlayerESP
```

[`repls/Fullbright.java`](repls/Fullbright.java) installs reversible client-side fullbright across
the complete client catalog. Through 1.21.1 it replaces Minecraft's final lightmap pixels
immediately before upload, after calculation-changing launch transformers such as the original
1.7.10 HardcoreDarkness mod. Minecraft 1.21.2+ generates the lightmap on the GPU, so that branch
overrides only reads of the gamma option selected by object identity; the saved option is never
changed. Install and restoration were visually verified in GTNH 2.7.3 with
HardcoreDarkness-MC1.7.10-1.7 active. Uninstall restores the transformed method:

```text
java -jar mcrepl.jar check repls/Fullbright.java
java -jar mcrepl.jar build repls/Fullbright.java
java -jar mcrepl.jar run <pid|+> repls/Fullbright.mcrepl --mode=client-main
java -jar mcrepl.jar uninstall <pid|+> Fullbright
```

[`repls/PerfRepl.java`](repls/PerfRepl.java) is the first payload-owned chunk-renderer prototype.
Its convention-discovered sidecar subclasses Vanilla's `SectionRenderDispatcher`, keeps profiling
state in ordinary fields, and loads a packaged backend marker. An exact constructor redirect makes
future dispatchers use that subclass; transactional post-install activation rebuilds an active
renderer only after the redirect is visible. Uninstall restores the constructor first and then
rebuilds Vanilla state. The current prototype deliberately delegates rendering unchanged while
measuring scheduling, actual section-compile time and failures, synchronous rebuild, and
upload-drain seams. Its payload-owned compiler is installed once during dispatcher construction,
so compilation profiling is an ordinary virtual call with no per-compile reflection, Mixin
callback, or side-state lookup. Installation's renderer rebuild immediately supplies a real
visible-section workload. The first real optimization independently adapts Embeddium's reusable
pose-stack strategy: each section compile receives a payload-owned stack that recycles its pose and
matrix objects instead of allocating them once per rendered block. Unsafe entries are discarded
when an operation can change Pose's hidden trusted-normal state, while the section compiler's
translate-only path remains allocation-free after the first entry at each stack depth. A controlled
Vanilla 1.21.3/Java 21 resident test used the first rebuild as warmup and measured the next three:
Vanilla compiled 1,324 sections in 3,942.142 ms (2.978 ms/section), while reuse compiled 1,306 in
3,842.235 ms (2.942 ms/section), about 1.2% faster. Direct JVM allocation accounting measured
152 bytes versus 0 bytes per steady-state pose push, avoiding about 267 MiB in the measured reuse
rounds. The implementation checks on the Fabric, Forge, NeoForge, and Vanilla 1.21.3 clients:

```text
java -jar mcrepl.jar check repls/PerfRepl.java
java -jar mcrepl.jar build repls/PerfRepl.java
java -jar mcrepl.jar run <pid> repls/PerfRepl.java --mode=client-main
java -jar mcrepl.jar run <pid> repls/PerfRepl.mcrepl --mode=client-main
java -jar mcrepl.jar uninstall <pid> PerfRepl
```

Its `dev.mcrepl.api.mixin` annotations intentionally implement a small post-classload-safe subset,
not arbitrary Sponge Mixin compatibility. `@Inject` adds exact static `void` handlers at `HEAD` or
normal `TAIL`; `@Replace` replaces a concrete instance/static method with an exact-typed handler;
`@ModifyReturn` filters every normal non-void return; and `@Redirect` replaces explicitly selected
instance/static invocations, field operations, or canonical `NEW`/`DUP`/constructor allocations.
Redirects name an exact typed owner/operation and must choose an ordinal or `all = true`; malformed
or unpaired allocation flows fail before retransformation. Value handlers use allocation-free
exact typed call sites: return modifiers retain the original result on failure, while replacements
and redirects propagate rather than fabricate one. Handlers remain in the submitted child class
loader; transformed game classes call them through the bootstrap bridge. See
[`POST_LOAD_MIXIN_SPEC.md`](specs/POST_LOAD_MIXIN_SPEC.md).
Static targets are inferred from the handler shape; `staticTarget = true` exists only to
disambiguate a static method whose first argument is itself the target class.

Every command supports command-specific help through `help <command>` or `<command> --help` (`-h`
also works). `help mappings status` documents the mapping catalog filters.

`mappings status` is read-only. Without filters it prints the provider-owned pinned catalog and the
dynamic Vanilla policy as JSON. All 32 stable pre-Mojmap Vanilla releases have exact pinned catalog
entries: all 32 have Feather profiles, and 21 also have MCP profiles.
Later exact Vanilla filters resolve only official manifest/version
metadata, report client/server availability and live-certification state, and do not download the
game JAR. It accepts `--cache`, `--offline`, and `--refresh`.

Cross-loader mappings are composed as a directed, weighted graph rather than a table of
source/loader pairs. Version-qualified source providers independently register edges such as
Feather→Calamus→official, MCP→SRG→official, and Yarn→Intermediary→official; runtime providers
independently register official→Vanilla/Fabric/Legacy Fabric/Forge edges. A deterministic
shortest-path search selects by total cost, edge count, and stable edge ID before any artifact is
downloaded. Only the selected edges are then materialized, with exact side, target identity, and
artifact provenance validation. `mappings status` reports both the resulting pipeline and its edge
IDs, while verbose compilation reports `graphPath`, `graphCost`, and compact per-edge providers.

`runtime` source uses the target's native namespace. Attached compilation automatically references
path-backed target game/mod classpath entries and records their paths and hashes as a reusable
target snapshot; `--classpath=<paths>` adds explicit dependencies. Non-addressable virtual/nested
loader origins are reported rather than silently omitted. The first friendly-name provider accepts any exact Vanilla version in the
official manifest that publishes the requested side's Mojmap mappings, plus named 26.1+ identity
distributions. Six dedicated-server boundaries from 1.14.4 through 26.2 are live-certified; the
three newest profiles also have client/integrated-server proof. It resolves official Mojang metadata
and ProGuard mappings, verifies upstream SHA-1 plus local SHA-256, selects the side-correct game
artifact and libraries, builds a content-keyed Mojmap compile JAR, and remaps resulting classes into obfuscated
runtimes. The named 26.1+ artifacts use an explicit identity profile without a redundant generated
JAR. An integrated server continues to use the client distribution's compile artifact while
execution independently selects the client or server lane. Twenty-one of the 32 stable releases
before Mojmap availability have exact pinned MCP profiles: 15 reuse authenticated Forge/MCP mapping
bundles without introducing Forge runtime code, while six use loader-neutral MCP/MCPConfig SRG
archives. The provider generates side-correct MCP and SRG intermediates, then remaps submissions
MCP→SRG→the verified Mojang-obfuscated runtime. Four dedicated-server releases currently pass live
late attach and offline replay; all 21 provider profiles materialize and replay offline. The 1.7.10
client path also validates the official library overlay. All 32 releases from 1.7.10 through 1.14.3
also use checksum-pinned Ornithe Calamus and Feather Gen2 artifacts. They generate side-correct
Feather compile JARs and remap submissions Feather→Calamus→official, then continue into the target's
Vanilla obfuscated, Fabric/Legacy Fabric Intermediary, or Forge SRG runtime. No neighboring release
is aliased. Every one of the 48 Fabric combinations in the generated target inventory has an exact
friendly-name profile. Versions 1.14 through 1.21.11 use checksum-pinned official-to-Intermediary
Tiny v1 artifacts; 1.14–1.14.3 layer exact Yarn mappings because official Mojmap did not yet exist,
while 1.14.4 onward accept Mojmap. Named 26.1+ distributions use the loader-reported
official/Mojmap identity path. Fabric 1.21.4 additionally pins Yarn `1.21.4+build.8`. Yarn profiles
generate side-correct named compile JARs through Tiny v2 and remap submissions back to Intermediary.
The provider deliberately exposes
Minecraft classes only; Fabric API, loader-development artifacts, target mods, and access wideners
are not yet automatic compile dependencies. There is no fabricated Yarn profile for 26.1+: its
friendly default remains Mojmap. Every one of the 16 Legacy Fabric combinations in
the generated release inventory, from 1.7.10 through 1.13.2, has an exact checksum-pinned Legacy
Yarn/Intermediary profile. The provider generates named compile JARs from each authenticated target
Intermediary artifact and remaps submissions directly back to Intermediary. Launchless universal
builds derive the same compile input from the authenticated official distribution through the exact
official-to-Intermediary edge, so they do not require a running Legacy Fabric instance.

Every one of the 55 Forge combinations in the generated target inventory has an exact profile for
its selected Loader build. The 15 historical releases through 1.14.3 compile MCP source and cover
classic SRG, compressed SRG, and TSRG1 with checksum-pinned stable MCP names. Versions 1.14.4 through
1.16.5 compile Mojmap through TSRG1, and 1.17.1 through 1.20.4 use official TSRG2. Forge 50 / Minecraft
1.20.6 switched its production runtime to Mojmap, so every generated release from there onward uses
an explicit Mojmap identity plan. Every required Forge artifact, userdev-declared MCPConfig, and
name overlay is checksum-pinned. This covers the core Minecraft ABI; compile inputs
are explicitly reported as unpatched, so Forge-added Minecraft members are not yet claimed.

Universal source uses `@ReplTarget`, optional repeatable `@SourceMapping`, and member-level `@Ver`
annotations from `dev.mcrepl.api`. `check` source-specializes, compiles, and dry-remaps every selected
stable catalog target without launching Minecraft; `--minecraft=<exact-version>` narrows `check` to
that version across all available loaders for a fast boundary loop. `build` performs the same proof
and writes a deterministic, source-free, whole-stream XZ/LZMA2 `.mcrepl` bundle; identical class and
resource bytes are content-addressed once across all target variants. Its default output is beside
the `.java` file. The
built-in catalog currently contains 218 version/loader combinations and treats client and dedicated
server separately, for 436 possible compile targets. The canonical `.java` remains the maintained
artifact. See [`UNIVERSAL_REPL_SPEC.md`](specs/UNIVERSAL_REPL_SPEC.md) for the source and bundle contract.

For a quick authoring check using the small closed-range test REPL:

```powershell
.\scripts\verify-universal-command.ps1 `
  -Jar .\build\libs\mcrepl.jar -Cache C:\path\to\mcrepl-cache
```

Pass `-Online` to populate missing mapping inputs. The source and output paths are also overridable;
the defaults exercise `UniversalSmokeRepl` without starting Minecraft.

NeoForge has its own javafml entrypoint and metadata, runtime/side/version detection, and mod-only
tick adapters for the original 1.20.2-1.20.4 event layout and the current split server/client tick
events. The stable release catalog records all 23 available NeoForge/Minecraft combinations. Thirteen
carry pinned representative Loader profiles; the other named-runtime releases use the same
authoritative Mojmap identity provider. Mojmap source uses an authenticated
Mojmap→official→TSRG2 plan on the historical Forge-namespace 1.20.1 release. Live server execution passes that 1.20.1 release, the original
1.20.2 event layout, and the modern 1.21.4 layout.
Historical 1.20.1 is identified as NeoForge through its platform-owned compatibility resource while
continuing to use the event API it actually exposes.

The artifact cache defaults to the platform user cache and can be changed with `--cache=<directory>`
or `-Dmcrepl.cache=<directory>`. `--offline` forbids downloads and `--refresh` refreshes provider
references. Minecraft artifacts, mappings, and generated named JARs are cached locally and are not
distributed inside mcREPL. Source compilation requires a JDK or `--javac=<path>`; attachment and
raw-class execution remain JRE-capable. See the reviewed
[`MAPPED_SOURCE_CLI_SPEC.md`](specs/MAPPED_SOURCE_CLI_SPEC.md) and current
[`MAPPED_SOURCE_CLI_RESULTS.md`](MAPPED_SOURCE_CLI_RESULTS.md).

The injector does not require a JDK. It first uses the JDK Attach API reflectively when available,
including across Java generations, and falls back to the current platform's bundled,
checksum-pinned jattach 2.2 binary when that API is absent or fails. This supports plain JRE
launchers and cross-Java attachment without relaunching through the target runtime. It still
respects HotSpot's normal attach permissions and cannot override an explicitly disabled attach
mechanism. Discovery records are stored under the per-user temporary `mcrepl` directory.

Each attach rotates the bearer token and supplies an explicit discovery path to the target, so
injector and game may use different `java.io.tmpdir` values. Discovery updates use owner-only POSIX
permissions or Windows ACLs and atomic replacement. Set `-Dmcrepl.jattach.dir=<executable-path>` on
the injector when the system temporary filesystem is mounted `noexec`; native attach is bounded to
30 seconds.

Synchronized work is cancellable only while queued. If its timeout expires after Minecraft's thread
has begun executing it, the response is HTTP 504 with `executionState=running-result-unknown`; the
code may still be running and must not be blindly retried. Transport and snippet executors are
separate, and at most two execution/uninstall requests may wait at once, leaving transport workers
available for authenticated status/stop requests. Additional execution/uninstall requests receive
HTTP 503 with `code=execution-busy` before being submitted.
Managed asynchronous cleanup uses a separate bounded lifecycle executor and the same 120-second
deadline; a started timeout is reported as `cleanup-running-result-unknown` while its installation
record remains in progress.
The CLI does not impose a shorter transport timeout on execution requests: it waits for the target's
structured result or its 120-second synchronized-execution deadline. This also lets startup-agent
requests survive long resource reloads before the first usable client tick.
Ordinary attach and asynchronous submissions do not transform Minecraft classes. A synchronized
server-main or client-main hook is selected and installed lazily by the first request for that lane,
then reused by later requests. A submission using mcREPL Mixins explicitly opts into post-load class
retransformation. Persistent submissions are retained under their entry-class identity and may
declare `public static uninstall(Map<String, Object>)` for payload-owned cleanup. `stop` removes
installed submissions before every mcREPL transformer, retransforms the affected targets,
severs their exact-typed call sites, verifies that its bridge calls are absent, and returns the
restoration ledger before closing the endpoint. The lifecycle rejects new runs while stopping,
and installation/cleanup code never executes while holding the process-wide lifecycle lock.
When payload state must be rebuilt only after its staged hooks are visible,
`Mixins.install(context, afterInstall, definitions...)` publishes the hook transaction and then
runs `afterInstall` in the same execution mode. Callback failure rolls the hooks back and runs the
payload's ordinary optional cleanup.

Run the focused mod-only capability-upgrade and post-load-hook lifecycle proof:

```powershell
.\scripts\run-late-mixin-upgrade-test.ps1 -Java C:\path\to\current-jdk\bin\java.exe
```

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

Run mapped friendly-name source against all 76 generated stable Vanilla releases. The runner selects
the exact MCP or Feather profile below 1.14.4 and official Mojmap thereafter; use
`-MinecraftVersion` for a focused subset:

```powershell
.\scripts\run-vanilla-mapped-server-matrix.ps1 `
  -Java8 C:\path\to\jdk8 -Java17 C:\path\to\jdk17 -Java21 C:\path\to\jdk21 `
  -Java25 C:\path\to\jdk25 -CliJava C:\path\to\current-jdk
```

The MCP-only 21-release subset remains available for provider-focused diagnosis:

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
.\scripts\setup-fabric-client.ps1 -Version 1.21.4
.\scripts\run-mojmap-client-test.ps1 -Version 1.21.4 -Fabric `
  -Java21 C:\path\to\jdk21 -CliJava C:\path\to\current-jdk
.\scripts\run-vanilla-client-test.ps1 -Activation agent-only `
  -Java C:\path\to\jdk25 -CliJava C:\path\to\current-jdk
```

Run the focused plain-JRE and cross-Java attach matrix:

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

Run friendly-name source against every generated Fabric release (Yarn for 1.14-1.14.3 and Mojmap
thereafter; use `-MinecraftVersion` for a focused subset):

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

The `resolve-fabric-mapping-profiles.ps1`, `resolve-forge-mapping-profiles.ps1`,
`resolve-neoforge-mapping-profiles.ps1`, and `resolve-vanilla-mcp-mapping-profiles.ps1` scripts are
maintainer tools for refreshing and checksumming authoritative mapping-profile inventories. They
write reports under `build/` and are not part of normal CLI or game execution.

Vanilla, Fabric, Legacy Fabric, Forge, and NeoForge are all required complete by default. Vanilla's
32 pinned old-release profiles and metadata-driven Mojmap policy are reported separately so dynamic
coverage is visible rather than disguised as a pinned artifact.

Run mapped source against every generated Forge target (use `-MinecraftVersion` for a focused
subset). Forge naming profiles are scoped to the exact Minecraft version and runtime namespace;
their pinned Forge build is mapping-artifact provenance, not a requirement that the running Forge
patch version match it. The report lists any Minecraft version without a mapping profile rather than
silently omitting it:

```powershell
.\scripts\run-forge-mapped-server-matrix.ps1 `
  -Java8 C:\path\to\jdk8 -Java17 C:\path\to\jdk17 `
  -Java21 C:\path\to\jdk21 -Java25 C:\path\to\jdk25
```

Run all five generated mapped-server catalogs in one checkpointed invocation:

```powershell
.\scripts\run-all-mapped-server-matrices.ps1 `
  -Java8 C:\path\to\jdk8 -ForgeJava8 C:\path\to\legacy-forge-java8 `
  -Java17 C:\path\to\jdk17 -Java21 C:\path\to\jdk21 `
  -Java25 C:\path\to\jdk25 -Resume
```

This is a 218-release/loader acceptance run, not an anchor suite. Each row executes mapped source online,
then repeats it from the CLI mapping cache with network access disabled. The aggregate report checks
the child reports' JAR hash, completion flag, exact result count, and PASS status.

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
is driven by the generated target inventory; mapped-source coverage is complete for all five
generated Vanilla, Fabric, Legacy Fabric, Forge, and NeoForge sets. Live certification is recorded
per generated release and activation instead of inferred from the transition witnesses.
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
exists. The current report contains 218 combinations: 76 Vanilla, 48 Fabric, 16 Legacy Fabric,
55 Forge, and 23 NeoForge.

Provision and execute the generated loader combinations rather than a hand-maintained anchor list:

```powershell
.\scripts\run-loader-release-matrix.ps1 `
  -Java8 C:\path\to\jdk8 -Java17 C:\path\to\jdk17 `
  -Java21 C:\path\to\jdk21 -Java25 C:\path\to\jdk25 `
  -CliJava C:\path\to\current-jdk
```

By default this runs mod-only, late-agent, startup-agent, installed-mod-to-late-agent upgrade, and
startup-agent-plus-mod execution for every one of the 139 loader targets. `-Loader`,
`-MinecraftVersion`, and `-Activation` select focused subsets. The shared
provisioner resolves exact loader artifacts from the generated report and emits normalized launch
metadata for Fabric, Legacy Fabric, legacy/plain/modern Forge, and both NeoForge coordinate eras.
`-PlanOnly -SkipTargetRefresh` emits the complete 695-row plan without provisioning or launching.
The complete live run is available through this driver but has not yet been recorded.

The single server-activation acceptance entry point combines those 695 loader cases with late-agent
and startup-agent execution on all 76 Vanilla releases:

```powershell
.\scripts\run-all-server-release-matrices.ps1 `
  -Java8 C:\path\to\jdk8 -ForgeJava8 C:\path\to\legacy-forge-java8 `
  -Java17 C:\path\to\jdk17 -Java21 C:\path\to\jdk21 `
  -Java25 C:\path\to\jdk25 -Resume
```

Its generated contract is 862 cases. `-Resume` reuses only PASS rows carrying the same distribution
JAR hash; the aggregate refuses incomplete, stale, short, or non-PASS child reports.

Provision and execute client-main synchronization across all 48 generated Fabric releases and all
five activation combinations:

```powershell
.\scripts\run-fabric-client-release-matrix.ps1 `
  -Java8 C:\path\to\jdk8 -Java17 C:\path\to\jdk17 `
  -Java21 C:\path\to\jdk21 -Java25 C:\path\to\jdk25 `
  -CliJava C:\path\to\current-jdk
```

`-PlanOnly` emits its complete 235-case contract. The matrix uses the generated exact Loader build
for each Minecraft release and checkpoints its report after every case. This client matrix is newly
implemented and is not yet a recorded certification result.

Legacy Fabric reuses the same owned Knot-client path with Legacy Fabric's authoritative launcher
metadata and checksum-pinned libraries:

```powershell
.\scripts\run-legacy-fabric-client-release-matrix.ps1 `
  -Java8 C:\path\to\jdk8 -Java25 C:\path\to\jdk25 `
  -CliJava C:\path\to\current-jdk
```

Its generated contract contains 16 releases × five activations = 80 client cases and is likewise
awaiting live certification.

Forge and NeoForge clients are provisioned into project-owned launcher roots from their exact
generated loader coordinates. The Forge/NeoForge installer output is normalized into the same client
hook runner, including legacy launch arguments, modern module/JVM arguments, assets, and the
version-named client JAR expected by ModLauncher:

```powershell
.\scripts\run-forge-client-release-matrix.ps1 `
  -Java8 C:\path\to\jdk8 -ForgeJava8 C:\path\to\legacy-forge-java8 `
  -Java17 C:\path\to\jdk17 -Java21 C:\path\to\jdk21 -Java25 C:\path\to\jdk25
.\scripts\run-neoforge-client-release-matrix.ps1 `
  -Java8 C:\path\to\jdk8 -Java17 C:\path\to\jdk17 `
  -Java21 C:\path\to\jdk21 -Java25 C:\path\to\jdk25
```

Every client row also compiles and runs a namespace-appropriate Minecraft source snippet online and
offline on `client-main`; a successful raw hook alone is not enough. Run the complete generated
client contract through one driver:

```powershell
.\scripts\run-all-client-release-matrices.ps1 `
  -Java8 C:\path\to\jdk8 -ForgeJava8 C:\path\to\legacy-forge-java8 `
  -Java17 C:\path\to\jdk17 -Java21 C:\path\to\jdk21 `
  -Java25 C:\path\to\jdk25 -Resume
```

`-PlanOnly` currently emits and verifies exactly 862 cases: 152 Vanilla, 240 Fabric, 80 Legacy
Fabric, 275 Forge, and 115 NeoForge. As with the server aggregate, green lane wrappers cannot hide
missing or stale child rows.

Run the entire generated release acceptance surface with one command and one resumable aggregate:

```powershell
.\scripts\run-full-release-acceptance.ps1 `
  -Java8 C:\path\to\jdk8 -ForgeJava8 C:\path\to\legacy-forge-java8 `
  -Java17 C:\path\to\jdk17 -Java21 C:\path\to\jdk21 `
  -Java25 C:\path\to\jdk25 -Resume
```

The client lane runs concurrently with the server work; mapped-server execution finishes before the
server activation lane reuses those owned server roots. The aggregate verifies 1,942 concrete cases:
218 mapped-server releases, 862 server activation cases, and 862 client activation cases.
`-PlanOnly` verifies the same counts without launching a game. A live run holds the tested JAR open
read-only and verifies its digest again before reporting completion, so a concurrent rebuild cannot
silently produce mixed-artifact evidence.

Use a legacy-compatible Java 8 for `-ForgeJava8`. Forge 1.16.4's ModLauncher 8 fails before mcREPL
starts on some newer Java 8 updates; Temurin 8u312 is a known-good matrix fixture. This is separate
from `-Java8`, which may point at a current Java 8 for Vanilla and Fabric.

For the owned Vanilla client and integrated server:

```powershell
.\scripts\setup-vanilla-client.ps1 -IncludeAssets
.\scripts\run-vanilla-client-test.ps1 -Activation agent-only
.\scripts\run-vanilla-client-test.ps1 -Activation premain-only
```

See [`GATE_D_RESULTS.md`](GATE_D_RESULTS.md) for current synchronization evidence and
[`UNIVERSAL_MCREPL_SPEC.md`](specs/UNIVERSAL_MCREPL_SPEC.md) for architecture and scope.

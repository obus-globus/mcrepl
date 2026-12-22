# mcREPL

mcREPL runs Java code inside a live Minecraft Java Edition process. You point it at a running
client or server and hand it a `.java` file. It compiles the file, remaps it to the names that
particular game uses, and executes it on the thread you asked for. It works on Vanilla, Fabric,
Legacy Fabric, Forge, and NeoForge, for every stable release from 1.7.10 through 26.4.1.

One `mcrepl.jar` does all of it. The same file is:

- a command-line tool that compiles and submits code,
- a graphical injector that lists running JVMs and takes files by drag and drop,
- a Java agent, attached to a running game or passed as `-javaagent` at startup,
- a mod for Fabric, Legacy Fabric, Forge, and NeoForge.

The jar runs on Java 8 through 25. It contains no Minecraft code and no mappings; those are
downloaded on first use and cached per user.

## What you can do with it

- **Run a one-off snippet** in a running game and read back its result. Compile against the game's
  own classpath, mods included, or against Mojmap, Yarn, MCP, or Feather names.
- **Hook classes the game has already loaded** with a small Mixin-like annotation set. Hooks are
  removed cleanly on uninstall, and `stop` verifies that every transformed class is back to normal.
- **Write one source file for many versions.** Declare the versions, loaders, and sides it covers,
  mark per-era members with `@Ver`, and `check` compiles it against every target without launching
  a game.
- **Ship a `.mcrepl` bundle.** `build` compiles every target into one file that runs on any
  matching game, on a plain JRE, with no compiler involved.

## Download

Each release on the [releases page](https://github.com/obus-globus/mcrepl/releases) carries
`mcrepl.jar`, its `mcrepl.jar.sha256`, and the license texts (`LICENSE.txt`,
`THIRD_PARTY_NOTICES.md`, `ASM-LICENSE.txt`, `jattach-LICENSE.txt`) as separate assets. Nothing
needs installing: run the jar, pass it as `-javaagent`, or drop it into a mods folder.

Compiling source needs a JDK on the CLI side, or an external compiler through `--javac=<path>`.
The game itself may run on a JRE.

## Quick start

Start Minecraft, then:

```text
java -jar mcrepl.jar candidates
java -jar mcrepl.jar attach +
java -jar mcrepl.jar run + Probe.java --source-namespace=mojmap
```

`candidates` lists the JVMs that look like Minecraft. `+` stands in for a PID whenever exactly one
candidate exists. `attach` loads mcREPL into the process. `run` compiles `Probe.java` against
Mojmap names, remaps it to whatever the game actually uses, and runs it:

```java
import dev.mcrepl.api.ReplMode;
import net.minecraft.client.Minecraft;

@ReplMode("client-main")
public class Probe {
    public static Object run() {
        Minecraft mc = Minecraft.getInstance();
        return mc.player == null ? "no player" : mc.player.position().toString();
    }
}
```

The entry class declares `run()` or `run(Map<String, Object> context)`. Whatever `run` returns is
printed by the CLI as a string. `@ReplMode` picks the thread: `client-main`, `server-main`, or
`async`, which is the default when the annotation is absent.

Running the jar with no arguments opens the graphical injector instead. It shows likely Minecraft
processes, including Prism Launcher and MultiMC launches, attaches when needed, lists the REPLs
resident in the selected game with an uninstall button each, and takes `.java` or `.mcrepl` files
by drag and drop. Dropping a file installs it, dropping a changed version of the same REPL replaces
it, and dropping the identical file again turns it off.

## Commands

| Command | What it does |
| --- | --- |
| `candidates [--all]` | List likely Minecraft JVMs, or every JVM. |
| `attach <pid\|+>` | Load mcREPL into a JVM, or upgrade the copy already in it. |
| `info <pid\|+>` | Print the target's version, loader, side, namespace, and capabilities as JSON. |
| `run <pid\|+> <file> [options]` | Compile and run a `.java` file, or run a `.mcrepl` bundle. |
| `toggle <pid\|+> <file>` | Install the REPL if absent, uninstall it if present. |
| `uninstall <pid\|+> <id\|file>` | Remove one resident REPL and run its cleanup. |
| `installed <pid\|+>` | List resident REPLs as JSON. |
| `check <source.java>` | Compile a universal REPL against every declared target. No game needed. |
| `build <source.java>` | Same as `check`, then write a `.mcrepl` bundle. |
| `prepare <pid\|+> <source.java> --out=<zip>` | Compile and remap for a target without executing. |
| `exec`, `exec-client`, `exec-server` | Submit already-compiled classes or a prepared archive. |
| `mappings status` | Print the mapping catalog as JSON. Read-only. |
| `stop <pid\|+>` | Uninstall every REPL, verify hook restoration, and shut mcREPL down. |

`help <command>` or `<command> --help` prints the options for each.

Every command that takes a PID also takes `+`. For `attach`, `+` resolves when the filtered
candidate list has exactly one entry. For the other commands it first looks for a single process
that already answers as mcREPL, then falls back to the candidate list. Zero or several matches are
an error, never a guess.

## Writing a REPL

### Runtime names or mapped names

`--source-namespace` says which names your source is written in.

| Namespace | Compiles against | Use it for |
| --- | --- | --- |
| `runtime` (default) | The attached game's real classpath, mods included | Mod APIs, reflection, and targets whose runtime names are already Mojmap: Forge 1.20.6+, NeoForge, everything 26.1+ |
| `mojmap` | Mojang's official names | Any 1.14.4+ target on any loader |
| `yarn` | Fabric's Yarn names | Fabric 1.14 to 1.14.3, where Mojmap does not exist, and Legacy Fabric 1.7.10 to 1.13.2 |
| `mcp` | MCP names | Vanilla and Forge from 1.7.10 to 1.14.3 |
| `feather` | Ornithe Feather names | Vanilla, Fabric, Legacy Fabric, and Forge from 1.7.10 to 1.14.3 |

`runtime` only works against an attached game. Compilation records the target's game and mod jars
by path and hash and reuses them while they are unchanged. Mapped namespaces compile against the
provider's Minecraft classes only. In both cases `--classpath=<paths>` adds more jars, such as
Fabric API or a mod, separated by the OS path separator.

`--minecraft=<version>` pins the exact version when the target cannot prove it, which happens on
Vanilla and on Forge. Fabric, Legacy Fabric, and NeoForge report their version themselves, and
there the flag only confirms it.

### Threads and timeouts

`@ReplMode` on the entry class, or `--mode` on the command line, chooses where `run` executes:

- `client-main` and `server-main` run on the game's tick thread and wait for the result for up to
  120 seconds. Work still queued when the deadline passes is cancelled. Work that has already
  started finishes on that thread, and the response reports `running-result-unknown`.
- `async` runs on a worker thread with no deadline.

At most two submissions run or wait at once. Further ones are refused with `execution-busy`
instead of queueing, so the endpoint stays responsive for `info` and `stop`.

### The context map

`run(Map<String, Object> context)` receives `instrumentation`, `mixins`, `activationModes`,
`runtime`, and `executionMode`. The `mixins` entry is what hooks use. A REPL that stays installed
may also declare `public static Object uninstall(Map<String, Object> context)` for its own
cleanup, which runs whenever the REPL is removed.

### Larger REPLs

A single `.java` file is the whole project until it is not. Put extra sources under `<Name>/src/`
and resources under `<Name>/resources/` beside the entry file, and they are picked up
automatically:

```text
FastRenderer.java
FastRenderer/src/dev/example/ChunkRenderer.java
FastRenderer/resources/assets/fast_renderer/shaders/chunk.glsl
```

Resources are reachable through the submitted class loader with `getResource`, `getResources`,
and `getResourceAsStream`. There is no project descriptor. The entry file alone carries
`@ReplTarget` and `@SourceMapping`; `@Ver` works in every file.

## Universal REPLs

A universal REPL is one source file that compiles for a whole range of Minecraft versions and
loaders. Three annotations from `dev.mcrepl.api` describe it:

- `@ReplTarget(versions, loaders, sides, defaultMapping)` declares the closed range the file
  covers. `check` and `build` expand it against the built-in catalog of stable releases.
- `@SourceMapping(value, versions, loaders, sides)` picks which names a part of that range is
  written in. It is repeatable.
- `@Ver(versions, loaders, sides)` keeps a field, method, constructor, or nested class only for
  matching targets.

Members selected by `@Ver` share a name by convention: `fly$classic` and `fly$modern` both
compile as `fly`, and call sites write `fly()`. Two surviving members with the same resulting
signature are an error. The same rule applies to nested classes, which is how one REPL carries
several per-era hook definitions under one name.

[`repls/EnableFlight.java`](repls/EnableFlight.java) is the smallest complete example. It covers
every client target from 1.7.10 through 26.4.1 in three branches:

```java
@ReplTarget(
    versions = "[1.7.10,26.4.1]",
    loaders = "*",
    sides = "client",
    defaultMapping = "feather")
@SourceMapping(value = "mojmap", versions = "[1.14.4,26.4.1]")
@ReplMode("client-main")
public final class EnableFlight {
    public static String run() {
        if (!enableFlight()) {
            return "No client player is currently available";
        }
        return "Client flight enabled until the next server ability sync";
    }

    @Ver(versions = "[1.7.10,1.14.3]")
    private static boolean enableFlight$featherClassic() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null) return false;
        minecraft.player.abilities.canFly = true;
        return true;
    }

    @Ver(versions = "[1.14.4,1.16.5]")
    private static boolean enableFlight$mojmapClassic() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null) return false;
        minecraft.player.abilities.mayfly = true;
        return true;
    }

    @Ver(versions = "[1.17,26.4.1]")
    private static boolean enableFlight$mojmapModern() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null) return false;
        minecraft.player.getAbilities().mayfly = true;
        return true;
    }
}
```

```text
java -jar mcrepl.jar check repls/EnableFlight.java
java -jar mcrepl.jar check repls/EnableFlight.java --minecraft=1.21.4
java -jar mcrepl.jar build repls/EnableFlight.java
java -jar mcrepl.jar run + repls/EnableFlight.mcrepl
```

`check` compiles and dry-remaps every target the annotations select, with no game running.
`--minecraft` narrows that to one version across its loaders for a fast edit loop. `build` does the
same and writes a `.mcrepl` bundle next to the source: a deterministic, source-free, XZ-compressed
file in which identical class bytes are stored once across all variants. Running a bundle needs no
compiler, so it works against a game on a plain JRE.

Running the annotated `.java` directly against an attached game also works. The file is
specialized for that one target and compiled with the mapping the annotations declare, so no
`--source-namespace` is needed.

The catalog currently holds 226 version and loader combinations. Client and dedicated server are
separate targets, so a REPL that declares both sides has up to 452 compile targets.

## Hooks

Hooks change methods in classes the game has already loaded, and are undone on uninstall. They are
declared with annotations from `dev.mcrepl.api.mixin` on a nested class and installed from `run`
with `Mixins.install(context, Definition.class, ...)`.

A definition class carries `@Mixin(TargetClass.class)` and static handler methods:

| Annotation | Effect |
| --- | --- |
| `@Inject(method, at = @At("HEAD"))`, `@At("TAIL")` | Call the handler at the start or the normal end of a `void` method. |
| `@Replace(method)` | Replace a method body with the handler. |
| `@ModifyReturn(method)` | Pass every normal return value through the handler, which receives the original value first. |
| `@Redirect(method, descriptor, at = @At(...))` | Replace one selected operation inside a method: `INVOKE`, `FIELD_GET`, `FIELD_SET`, or `NEW`, chosen by `owner`, `name`, and `ordinal` or `all = true`. |

A handler for an instance method receives the receiver as its first parameter; a handler for a
static method does not. When both shapes exist, `staticTarget = true` picks the static one.

Handlers stay in the REPL's own class loader. The transformed game method reaches them through a
small bridge on the bootstrap class path, so no game class ever references REPL code directly.
When a handler is no longer active, its call site does something predictable: injects are
skipped, return modifiers keep the original value, and replacements and redirects throw.

`Mixins.install(context, afterInstall, definitions...)` runs a callback on the same thread once
the hooks are visible and rolls the hooks back if the callback fails. That is how
[`repls/PerfRepl.java`](repls/PerfRepl.java) rebuilds the chunk renderer right after redirecting
its constructor.

[`repls/Fullbright.java`](repls/Fullbright.java) is a complete hook REPL. Its branch for games
that build the lightmap on the GPU overrides one option read:

```java
public static Object run(Map<String, Object> context) throws Exception {
    return Mixins.install(context, LightmapHook.class);
}

@Ver(versions = "[1.21.2,26.4.1]")
@Mixin(net.minecraft.client.OptionInstance.class)
static final class LightmapHook$gpuLightmap {
    @ModifyReturn(method = "get")
    static Object overrideGamma(Object original, net.minecraft.client.OptionInstance self) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft != null && minecraft.options != null && self == minecraft.options.gamma()) {
            return Double.valueOf(1000.0D);
        }
        return original;
    }
}
```

Hooks need `Instrumentation`. An attached or startup agent has it; a jar that only sits in the
mods folder does not. When a hook REPL is submitted to a mod-only mcREPL, the CLI attaches the
agent first and then submits. Ordinary snippets never transform game classes.

## Resident REPLs

A REPL that installs hooks, or otherwise wants to stay, is kept under its entry class name. `run`
is create-only, so running the same class again reports a conflict. `run --replace` swaps the
installed generation for a new one in a single step. `toggle` turns a REPL off if present and on if
absent, `uninstall` removes it, and `installed` lists what is there. `stop` removes everything,
restores every transformed class, confirms no bridge calls remain, and shuts the endpoint down.

```text
java -jar mcrepl.jar run + repls/PlayerESP.mcrepl
java -jar mcrepl.jar installed +
java -jar mcrepl.jar toggle + repls/PlayerESP.mcrepl
java -jar mcrepl.jar uninstall + PlayerESP
```

## Example REPLs

The [`repls/`](repls/) directory holds four finished REPLs. Each covers every client target from
1.7.10 through 26.4.1 on all five loaders, declares `@ReplMode("client-main")`, and is built and run
the same way:

```text
java -jar mcrepl.jar check repls/<Name>.java
java -jar mcrepl.jar build repls/<Name>.java
java -jar mcrepl.jar run + repls/<Name>.mcrepl
```

**[EnableFlight](repls/EnableFlight.java)** sets the local player's may-fly ability so the client
lets you take off. It sends no packet, so the server's next ability sync undoes it. It is a
one-shot action with nothing to uninstall, and the smallest complete universal REPL here.

**[Fullbright](repls/Fullbright.java)** makes everything bright without changing the saved gamma
setting. Through 1.21.1 the lightmap is computed on the CPU, so the REPL redirects the final texture
upload and fills the pixels with white immediately before it. That is deliberately later than
lighting transformers such as the original 1.7.10 HardcoreDarkness mod, so it wins over them. From
1.21.2 the lightmap is generated on the GPU, so that branch overrides reads of the gamma option
instead, selected by object identity, and leaves every other option alone. Uninstall restores the
transformed method.

**[PlayerESP](repls/PlayerESP.java)** draws a red bounding box around every other player, visible
through terrain, until uninstalled. Classic releases draw an immediate always-on-top line pass.
Intermediate releases keep Vanilla's line format, shaders, and batching but use a no-depth render
state. 1.21.11 and later use Vanilla's own always-on-top gizmos. Because `run` is create-only,
running it a second time reports a conflict; use `toggle`, `uninstall`, or `run --replace`.

**[PerfRepl](repls/PerfRepl.java)** replaces Vanilla's chunk-section renderer with a subclass that
profiles it, and shows what a REPL with a sidecar looks like. The sidecar under `PerfRepl/src/`
subclasses `SectionRenderDispatcher`, keeps its profiling state in ordinary fields, and loads a
packaged resource marker. A `@Redirect` on the dispatcher's constructor makes future dispatchers
use the subclass, and the two-argument `Mixins.install` rebuilds the active renderer only after
that redirect is visible. Uninstall restores the constructor first and then rebuilds Vanilla state.
The renderer still renders through Vanilla's own code while the profiler measures scheduling,
section compile time and failures, synchronous rebuilds, and upload draining.

PerfRepl also carries a pose-stack optimization adapted from Embeddium. Each section compile gets a
stack that recycles its pose and matrix objects instead of allocating them once per rendered
block; entries are discarded when an operation could change the pose's hidden trusted-normal
state, and the compiler's translate-only path stays allocation-free after the first entry at each
depth. On a Vanilla 1.21.3 client on Java 21, with the first rebuild as warmup and the next three
measured:

| | Sections | Total | Per section |
| --- | --- | --- | --- |
| Vanilla | 1,324 | 3,942 ms | 2.978 ms |
| Pose reuse | 1,306 | 3,842 ms | 2.942 ms |

That is about 1.2% faster. Allocation accounting measured 152 bytes per steady-state pose push for
Vanilla against 0 for reuse, about 267 MiB saved over the measured rounds. PerfRepl is checked
against the Fabric, Forge, NeoForge, and Vanilla 1.21.3 clients.

## How it attaches

mcREPL can enter a game four ways, and they combine:

- **Late attach.** `attach` loads the jar into a running JVM. The injector runs on a JRE. It uses
  the JDK Attach API reflectively when one is available and falls back to a bundled,
  checksum-pinned jattach 2.2 binary when it is not. Attaching across Java generations works in
  both directions, 8 to 25 and 25 to 8.
- **Startup agent.** `-javaagent:mcrepl.jar` on the game's command line.
- **Mod.** The jar in the mods folder of Fabric, Legacy Fabric, Forge, or NeoForge. A mod-only
  mcREPL has no `Instrumentation`, so it reaches the tick thread through the loader (Mixin on
  Fabric, the event bus on Forge and NeoForge) and cannot install hooks until an agent joins it.
  If activation fails during mod construction, the error is logged and the game starts without
  mcREPL.
- **Both.** Attaching to a game that already runs mcREPL as a mod gives it `Instrumentation`.

The CLI talks to the game over loopback HTTP with a bearer token that rotates on every attach.
Discovery records live in `<java.io.tmpdir>/mcrepl-<user>` with owner-only permissions.

Attaching is also how you upgrade. The jar's agent entry point is a small stable stub that loads
the real payload from the attached jar in an isolated class loader, so a JVM already holding an
older mcREPL still runs the newer one. Attaching the same version joins the running core.
Attaching a different version, newer or older, replaces it: the old core uninstalls its REPLs and
restores its hooks first, and the output reports what was removed. The CLI does this on its own
when a submission needs something the running core lacks, and warns about the REPLs it will remove.

`attach` hands the JVM an immutable copy of the jar from the per-user cache rather than
`mcrepl.jar` itself, so rebuilding the jar while a game runs is safe.

## Mappings

Mapped namespaces are resolved through a graph of mapping edges rather than a fixed table.
Source providers register edges such as Feather→Calamus→official, MCP→SRG→official, and
Yarn→Intermediary→official. Loader providers register official→Vanilla, Fabric, Legacy Fabric,
Forge, and NeoForge. A deterministic shortest-path search picks the route before anything is
downloaded, and only the artifacts on that route are fetched, each verified against a pinned
checksum. This is why Yarn source for 1.21.4 also runs on NeoForge 1.21.4. Where the runtime
already uses the source names, the route has zero steps.

Coverage, from the generated target inventory:

| Loader | Releases | Source names |
| --- | --- | --- |
| Vanilla | 78, 1.7.10 through 26.4.1 | Mojmap from 1.14.4. Feather for all 32 earlier releases, MCP for 21 of them. |
| Fabric | 50 | Mojmap from 1.14.4. Yarn for 1.14 to 1.14.3, and pinned for 1.21.4. |
| Legacy Fabric | 16, 1.7.10 through 1.13.2 | Legacy Yarn. |
| Forge | 57 | MCP through 1.14.3, Mojmap from 1.14.4. Forge 50 (1.20.6) made Mojmap the runtime namespace. |
| NeoForge | 25 | Mojmap. |

Artifacts are cached under the platform user cache, or under `--cache=<dir>` or
`-Dmcrepl.cache=<dir>`. `--offline` forbids downloads and `--refresh` re-reads provider metadata.
Nothing from Mojang or the loaders is redistributed inside `mcrepl.jar`.

`mappings status` prints the catalog as JSON; `--minecraft` and `--loader` filter it.

## Building from source

You need:

- A JDK 17 or newer to run Gradle. The wrapper downloads Gradle 9.3.1 itself.
- A Java 8 JDK and a Java 17 JDK as Gradle toolchains. Gradle finds them by auto-detection, or you
  point it at them with `-Dorg.gradle.java.installations.fromEnv=JAVA8_HOME,JAVA17_HOME` or with
  `org.gradle.java.installations.paths` in a local, gitignored `gradle.properties`. The build does
  not download toolchains.

```powershell
.\gradlew.bat clean prepareMcRepl inspectUniversalJar
java -jar build\libs\mcrepl.jar
```

Compilation targets Java 8 bytecode. The build writes two jars:

- `build/libs/mcrepl.jar`, the one to use.
- `build/libs/mcrepl-stored.jar`, tree-shaken with R8 and with every entry stored uncompressed, so
  that a wrapper such as [jexe](https://github.com/obus-globus/jexe) can compress the whole jar as
  one stream. It is not obfuscated.

CI (`.github/workflows/build-and-test.yml`) builds with Temurin 8, 17, and 25 and runs the JRE
attach matrix. A release is cut by pushing a tag `v<version>` that matches `version` in
`build.gradle.kts`; `release.yml` builds the jar and attaches it, its checksum, and the license
texts to a GitHub release.

## Verification

`scripts/` holds PowerShell 7 scripts that provision real game installs and run mcREPL against
them. They run on Windows and take JDKs as `-Java8`, `-Java17`, `-Java21`, and `-Java25`, each a
JDK directory or a `java` executable; the client scripts default those to `$env:JAVA8_HOME` and
so on. `run-jre-attach-test.ps1` also runs on Linux and is what CI runs.

Fast checks that need no game:

- `run-local-agent-test.ps1` covers late attach, premain, the transformer, the catalog, and the UI
  on a plain JVM.
- `run-jre-attach-test.ps1 -Java8 <jdk8> -Java25 <jdk25>` attaches JRE 8 to JRE 8, JRE 8 to
  Java 25, JDK 25 to JRE 8, and JDK 25 to JDK 25.
- `run-late-mixin-upgrade-test.ps1 -Java <jdk>\bin\java.exe` upgrades a mod-only mcREPL to an
  agent and installs hooks through it.
- `verify-universal-command.ps1 -Jar <jar> -Cache <dir>` runs `check` and `build` on a small test
  REPL. `-Online` fetches missing mapping inputs.
- `inventory-vanilla-hooks.ps1` checks every stable Vanilla server jar since 1.7.10 against the
  hook catalog and fails unless each matches exactly one plan.
- `resolve-target-matrix.ps1` regenerates the 226-combination target inventory from the loaders'
  own metadata.

Gradle's opt-in `verifyReleaseArtifacts` task downloads one named release (26.1 or later) and
resolves its mapped sources for every catalogued loader and side, online and again offline. It takes
the newest catalogued release, or `-PminecraftRelease=<version>`. `verify<Provider>` tasks do the
same for the pinned profiles of each mapping provider.

The full acceptance run provisions every catalogued release and executes mapped source and every
activation mode against it:

```powershell
.\scripts\run-full-release-acceptance.ps1 `
  -Java8 C:\path\to\jdk8 -ForgeJava8 C:\path\to\legacy-forge-java8 `
  -Java17 C:\path\to\jdk17 -Java21 C:\path\to\jdk21 `
  -Java25 C:\path\to\jdk25 -Resume
```

It verifies 2,018 cases: 226 mapped-server releases run online and again offline from cache, 896
server activation cases, and 896 client activation cases. `-PlanOnly` checks the plan without
launching anything. `-Resume` reuses passing rows from an earlier run of the same jar, and the
aggregate refuses stale or incomplete child reports. `-ForgeJava8` is the Java 8 used for Forge
targets and defaults to `-Java8`.

Its parts run on their own:

| Script | Scope |
| --- | --- |
| `run-all-mapped-server-matrices.ps1` | Mapped source on every Vanilla, Fabric, Legacy Fabric, Forge, and NeoForge server. One `run-<loader>-mapped-server-matrix.ps1` per loader. |
| `run-all-server-release-matrices.ps1` | Mod-only, late-agent, startup-agent, mod-then-agent, and agent-plus-mod activation on every server. `run-loader-release-matrix.ps1` and `run-vanilla-release-matrix.ps1` split it by loader kind. |
| `run-all-client-release-matrices.ps1` | The same activations on every client, plus a `client-main` snippet online and offline. One `run-<loader>-client-release-matrix.ps1` per loader. |
| `run-target-identity-matrix.ps1` | Exact version, loader, and namespace detection at family boundaries, with a multi-class submission in every game. |
| `setup-vanilla-client.ps1`, `setup-fabric-client.ps1`, then `run-vanilla-client-test.ps1` or `run-mojmap-client-test.ps1` | One provisioned client and its integrated server. |

The matrix scripts take `-MinecraftVersion`, and where it applies `-Loader` and `-Activation`,
to run a subset. The `resolve-*-mapping-profiles.ps1` scripts refresh and checksum the pinned
mapping profiles; they are maintainer tools and write their reports under `build/`.

## License

mcREPL is MIT licensed; see [`LICENSE`](LICENSE). The bundled third-party components (ASM,
jattach, XZ for Java) and their licenses are listed in
[`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md). Every release carries the license texts beside
`mcrepl.jar`.

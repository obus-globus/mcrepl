# Third-party notices

mcREPL is released under the MIT License: the repository file `LICENSE`, shipped beside the jar as
the release asset `LICENSE.txt`. `mcrepl.jar` embeds the components below. Their license texts
travel beside the jar as assets of each GitHub release at
https://github.com/obus-globus/mcrepl/releases (`LICENSE.txt`, `THIRD_PARTY_NOTICES.md`,
`ASM-LICENSE.txt`, `jattach-LICENSE.txt`) and stay out of the jar itself.

## ASM

The universal JAR embeds and relocates ASM 9.9.1 (`org.ow2.asm:asm`, `asm-commons`, and
`asm-tree`) under `dev.mcrepl.universal.internal.asm`. ASM is distributed under its BSD 3-Clause
license. The license text is upstream's file, stored in the repository as
`licenses/ASM-LICENSE.txt` and shipped beside the jar as the release asset `ASM-LICENSE.txt`.

## jattach

- Project: https://github.com/jattach/jattach (previously published as apangin/jattach)
- Copyright: jattach authors
- Version: 2.2 official release binaries
- License: Apache License 2.0
- Bundled files: `META-INF/mcrepl/jattach/jattach-*` inside the jar, from the repository
  directory `src/main/resources/META-INF/mcrepl/jattach/`

Licensed under the Apache License, Version 2.0 (the "License"); you may not use these files except
in compliance with the License. The license text is upstream's `LICENSE` at tag v2.2, stored in the
repository as `src/main/resources/META-INF/mcrepl/jattach/LICENSE.txt` and shipped beside the jar
as the release asset `jattach-LICENSE.txt`.

The binaries are byte-identical to the official jattach v2.2 release assets published at
https://github.com/jattach/jattach/releases/tag/v2.2. Their SHA-256 values are recorded in
`CHECKSUMS.sha256` and `PROVENANCE.md` next to the binaries inside the jar, checked during the
mcREPL build, and checked again before an extracted executable is run.

## XZ for Java

The universal JAR embeds and relocates XZ for Java 1.9 (`org.tukaani:xz`) under
`dev.mcrepl.universal.internal.xz`. XZ for Java is in the public domain; the upstream project is
https://tukaani.org/xz/java.html. It reads the compressed mapping table shipped by classic Forge
and writes and reads the XZ/LZMA2 stream of `.mcrepl` bundles.

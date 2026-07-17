# Third-party notices

## ASM

The universal JAR embeds and relocates ASM 9.9.1 (`org.ow2.asm:asm`) under
`dev.mcrepl.universal.internal.asm`. ASM is distributed under its BSD 3-Clause license. The external
license text is stored at [`licenses/ASM-LICENSE.txt`](licenses/ASM-LICENSE.txt).

## jattach

- Project: [apangin/jattach](https://github.com/apangin/jattach)
- Author: Andrei Pangin
- Version: 2.2 official release binaries
- License: Apache License 2.0
- Bundled files: `src/main/resources/META-INF/mcrepl/jattach/jattach-*`

Copyright 2021 Andrei Pangin

Licensed under the Apache License, Version 2.0 (the "License"); you may not use these files except
in compliance with the License. You may obtain a copy of the License in
[`src/main/resources/META-INF/mcrepl/jattach/LICENSE.txt`](src/main/resources/META-INF/mcrepl/jattach/LICENSE.txt).

The binaries are byte-identical to the official jattach v2.2 release assets published at
https://github.com/jattach/jattach/releases/tag/v2.2. Their SHA-256 values are recorded in
`CHECKSUMS.sha256`, checked during the mcREPL build, and checked again before an extracted
executable is run.

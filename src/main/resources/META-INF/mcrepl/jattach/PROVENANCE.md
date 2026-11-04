# Vendored jattach binaries

These binaries provide the HotSpot attach protocol when the JVM running the mcREPL injector does
not include the JDK Attach API.

- Upstream: https://github.com/jattach/jattach (copyright jattach authors)
- Version: jattach 2.2 official release binaries
- License: Apache License 2.0. The license text is `LICENSE` in the upstream repository at tag
  v2.2 and ships beside `mcrepl.jar` as the `jattach-LICENSE.txt` asset of each mcREPL release at
  https://github.com/obus-globus/mcrepl/releases.
- Immediate source: the official v2.2 release assets at
  https://github.com/jattach/jattach/releases/tag/v2.2 (`jattach-linux-x64.tgz`,
  `jattach-linux-arm64.tgz`, `jattach-macos.zip`, `jattach-windows.zip`)

The binaries are stored unchanged. `CHECKSUMS.sha256`, the build verification, and the runtime
extractor all pin the following SHA-256 values:

| File | SHA-256 |
|---|---|
| `jattach-linux-x64` | `a08cb795a1e8d11ea6c2dd6adf8c9edead9a7c3bbca07681dad79cc3eaec0ef4` |
| `jattach-linux-arm64` | `a2b015914a1e7db4387884d68e5970e2473aea26e3309153644ce2d66a046293` |
| `jattach-macos` | `e0a397ab291954d4aa1b980a3ffa78a6792c59bb1bd3b7ed43a55966801bfdd9` |
| `jattach-windows-x64.exe` | `0a2358700b1294fdd7f3db23b28e4d9e5577025d694c3abf851bed9d73c9c1b1` |

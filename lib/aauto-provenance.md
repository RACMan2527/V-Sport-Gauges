# Android Auto SDK binary provenance (engineering record)

Existing local artifact: `lib/aauto.aar` (313859 bytes).
Git blob: `678f4afb0434ceb97b23c2237ce4489bc52b4394`
SHA-256: `b7509a5a54672a9bd4e822c8aec8f722c26e71a4a6710c502b53b26c41c81c04`

The same blob is present on master 3.28.23 and on the development branch as of 2026-12-20. V-Sport's historical commit [38d36950](https://github.com/RACMan2527/V-Sport-Gauges/commit/38d36950a76a2248b991fe2324adb9e5b1c58cff) replaced a submodule pinned to [cupral/aauto-sdk ad54fd27](https://github.com/cupral/aauto-sdk/tree/ad54fd2722cbeebd9e52ec71809735aba8d05291) with the local AAR. That upstream archive is not identical to the existing file.

Archive comparison (no decompilation; SHA-256 comparison of uncompressed entries):

| Upstream revision | AAR SHA-256 | Identical classes.jar file entries |
|---|---|---:|
| [ad54fd27](https://github.com/cupral/aauto-sdk/tree/ad54fd2722cbeebd9e52ec71809735aba8d05291) | 9ecf5802d0003fcc742665b646f358581dd49a2d3d1f0dd980e4c346022e284f | 201/294 |
| [cd704f4c](https://github.com/cupral/aauto-sdk/tree/cd704f4c9efa2371106f857ef4c93edb31ae4e9a) | 5130a178f7ebbe032ae3a1f9a6e00dc6290ada87262ab4c0c6988b4bef22f035 | 201/294 |
| [410af71a](https://github.com/cupral/aauto-sdk/tree/410af71af5f996148d5405b65d5bbc7cc38263fb) | 31667d02be4c4b813f185dbbf5f987275be8db0f2d25e7e85f151dfadd4da0f5 | 293/294 |

The closest archive is April 2019 revision 410af71a. It is not an exact match: one JAR entry and multiple AAR entries differ, including the manifest. The original SDK authorship, corresponding exact source and redistribution permission have not been established. The cupral repository provides APK-derived build tooling, not an independently licensed SDK source distribution; its dex-tools license is not an SDK license. No SDK license or notice was found in the four inspected AARs or their nested classes.jar files. The [original SDK repository](https://github.com/martoreto/aauto-sdk) reports that it was taken down at Google's request.

Disposition: keep the existing binary unchanged for compatibility investigation; enforce its SHA-256 during development-branch dependency CI. This verifies integrity, not ownership, permission, safety or source completeness. Obtain appropriate rights or a supported/licensed replacement and qualify projection behavior before claiming a redistributable, fully source-controlled 4.0.0 release. Do not replace the artifact with a similar archive, reconstruct its implementation or infer licensing from V-Sport's own license.

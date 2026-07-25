# Dependency and Runtime Source Provenance

This document records the dependency and runtime evidence verified for the
PalmForge source tree on 2026-07-22. It distinguishes a verified artifact or
source ref from a source correspondence that cannot be proven from the
available upstream metadata.

## Verification scope

The audit covered:

- Direct Gradle dependencies declared by `app`, `termux-shared`,
  `terminal-view`, and `terminal-emulator`.
- The resolved `releaseRuntimeClasspath`, including non-Apache transitive
  dependencies.
- The desugared JDK library embedded by the Android build.
- The stock Termux ARM64 bootstrap and every package in its embedded
  `var/lib/dpkg/status` file.
- The Codex Termux archive added to the generated PalmForge bootstrap.

The Gradle runtime tree can be reproduced with:

```text
gradlew :app:dependencies --configuration releaseRuntimeClasspath --console=plain
```

## Gradle runtime dependencies

### Direct declarations

| Coordinate | Version | License | Evidence |
| --- | --- | --- | --- |
| `androidx.annotation:annotation` | 1.9.0 | Apache-2.0 | https://dl.google.com/dl/android/maven2/androidx/annotation/annotation/1.9.0/annotation-1.9.0.pom |
| `androidx.core:core` | 1.13.1 | Apache-2.0 | https://dl.google.com/dl/android/maven2/androidx/core/core/1.13.1/core-1.13.1.pom |
| `androidx.drawerlayout:drawerlayout` | 1.2.0 | Apache-2.0 | https://dl.google.com/dl/android/maven2/androidx/drawerlayout/drawerlayout/1.2.0/drawerlayout-1.2.0.pom |
| `androidx.preference:preference` | 1.2.1 | Apache-2.0 | https://dl.google.com/dl/android/maven2/androidx/preference/preference/1.2.1/preference-1.2.1.pom |
| `androidx.viewpager:viewpager` | 1.0.0 | Apache-2.0 | https://dl.google.com/dl/android/maven2/androidx/viewpager/viewpager/1.0.0/viewpager-1.0.0.pom |
| `androidx.appcompat:appcompat` | 1.6.1 | Apache-2.0 | https://dl.google.com/dl/android/maven2/androidx/appcompat/appcompat/1.6.1/appcompat-1.6.1.pom |
| `androidx.window:window` | 1.1.0 | Apache-2.0 | https://dl.google.com/dl/android/maven2/androidx/window/window/1.1.0/window-1.1.0.pom |
| `com.google.android.material:material` | 1.12.0 | Apache-2.0 | https://dl.google.com/dl/android/maven2/com/google/android/material/material/1.12.0/material-1.12.0.pom |
| `com.google.guava:guava` | 24.1-jre | Apache-2.0 | https://repo.maven.apache.org/maven2/com/google/guava/guava-parent/24.1-jre/guava-parent-24.1-jre.pom |
| `com.google.guava:listenablefuture` | 9999.0-empty-to-avoid-conflict-with-guava | Apache-2.0; empty conflict-avoidance artifact | https://repo.maven.apache.org/maven2/com/google/guava/listenablefuture/9999.0-empty-to-avoid-conflict-with-guava/listenablefuture-9999.0-empty-to-avoid-conflict-with-guava.pom |
| `io.noties.markwon:core` | 4.6.2 | Apache-2.0 | https://repo.maven.apache.org/maven2/io/noties/markwon/core/4.6.2/core-4.6.2.pom |
| `io.noties.markwon:ext-strikethrough` | 4.6.2 | Apache-2.0 | https://repo.maven.apache.org/maven2/io/noties/markwon/ext-strikethrough/4.6.2/ext-strikethrough-4.6.2.pom |
| `io.noties.markwon:linkify` | 4.6.2 | Apache-2.0 | https://repo.maven.apache.org/maven2/io/noties/markwon/linkify/4.6.2/linkify-4.6.2.pom |
| `io.noties.markwon:recycler` | 4.6.2 | Apache-2.0 | https://repo.maven.apache.org/maven2/io/noties/markwon/recycler/4.6.2/recycler-4.6.2.pom |
| `org.lsposed.hiddenapibypass:hiddenapibypass` | 6.1 | Apache-2.0 | https://repo.maven.apache.org/maven2/org/lsposed/hiddenapibypass/hiddenapibypass/6.1/hiddenapibypass-6.1.pom |
| `commons-io:commons-io` | 2.5 | Apache-2.0 plus NOTICE | https://repo.maven.apache.org/maven2/commons-io/commons-io/2.5/commons-io-2.5.jar |
| `com.termux:termux-am-library` | v2.0.0 | Apache-2.0 | https://jitpack.io/com/termux/termux-am-library/v2.0.0/termux-am-library-v2.0.0.pom |

The Markwon source tag resolves to commit
`6f8b8e71f57ffd9b25cc02f99a301b4f06550f77`; HiddenApiBypass v6.1 resolves
to `71aaad4ce558530b4788da67d0e3d9bb3596e9d3`; and Termux AM library
v2.0.0 resolves to `d979ee308d52c59c6265ed9d9e254c97702ee4fb`.

### Material transitive dependencies

The resolved tree contains AndroidX modules from the activity, annotation,
appcompat, arch, cardview, collection, concurrent, constraintlayout,
coordinatorlayout, core, cursoradapter, customview, documentfile,
drawerlayout, dynamicanimation, emoji2, fragment, interpolator, legacy,
lifecycle, loader, localbroadcastmanager, preference, print, profileinstaller,
recyclerview, resourceinspection, savedstate, slidingpanelayout, startup,
tracing, transition, vectordrawable, versionedparcelable, viewpager,
viewpager2, and window families. These are Apache-2.0 components from the
AndroidX source repository:

https://android.googlesource.com/platform/frameworks/support/

Official GitHub mirror: https://github.com/androidx/androidx

The selected Kotlin runtime is 1.8.22. The selected kotlinx.coroutines
runtime is 1.6.4. Both are Apache-2.0. Versioned evidence:

- https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/kotlin-stdlib/1.8.22/kotlin-stdlib-1.8.22.pom
- https://repo.maven.apache.org/maven2/org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm/1.6.4/kotlinx-coroutines-core-jvm-1.6.4.pom

### Non-Apache and attribution-sensitive transitives

| Coordinate | Selected version | License | Evidence |
| --- | --- | --- | --- |
| `com.atlassian.commonmark:commonmark` | 0.13.0 | BSD-2-Clause | https://repo.maven.apache.org/maven2/com/atlassian/commonmark/commonmark-parent/0.13.0/commonmark-parent-0.13.0.pom |
| `com.atlassian.commonmark:commonmark-ext-gfm-strikethrough` | 0.13.0 | BSD-2-Clause | https://github.com/atlassian/commonmark-java/tree/f7716897f9e37f03d023cf713e92a5b1ced59bc1 |
| `org.checkerframework:checker-compat-qual` | 2.0.0 | Mixed: MIT and GPL-2.0 with Classpath Exception | https://repo.maven.apache.org/maven2/org/checkerframework/checker-compat-qual/2.0.0/checker-compat-qual-2.0.0.pom |
| `org.codehaus.mojo:animal-sniffer-annotations` | 1.14 | MIT | https://repo.maven.apache.org/maven2/org/codehaus/mojo/animal-sniffer-parent/1.14/animal-sniffer-parent-1.14.pom |
| `com.google.code.findbugs:jsr305` | 1.3.9 | Apache-2.0, with three files under CC BY 2.5 | https://repo.maven.apache.org/maven2/com/google/code/findbugs/jsr305/1.3.9/jsr305-1.3.9-sources.jar |
| `com.google.errorprone:error_prone_annotations` | 2.15.0 | Apache-2.0 | https://repo.maven.apache.org/maven2/com/google/errorprone/error_prone_annotations/2.15.0/error_prone_annotations-2.15.0.pom |
| `com.google.j2objc:j2objc-annotations` | 1.1 | Apache-2.0 | https://repo.maven.apache.org/maven2/com/google/j2objc/j2objc-annotations/1.1/j2objc-annotations-1.1-sources.jar |
| `org.jetbrains:annotations` | 13.0 | Apache-2.0 | https://repo.maven.apache.org/maven2/org/jetbrains/annotations/13.0/annotations-13.0.pom |

The CommonMark license copied from the 0.13.0 JAR is in
`LICENSES/CommonMark-BSD-2-Clause.txt`. The Apache Commons IO 2.5 JAR's
`META-INF/LICENSE.txt` and `META-INF/NOTICE.txt` are reproduced verbatim in
`LICENSES/Commons-IO-LICENSE.txt` and `LICENSES/Commons-IO-NOTICE.txt`.

The attribution-sensitive artifacts above were checked at the following
evidence boundaries:

- Checker Framework tag `checker-framework-2.0.0` resolves to commit
  `73838f96c661ba21d3f1d02e14597a5878661267`. Its complete `LICENSE.txt` is
  reproduced verbatim in `LICENSES/Checker-Framework-2.0.0-LICENSE.txt`.
  That license grants MIT terms to annotations and identified utility classes,
  while the rest of the framework is generally GPL-2.0 with the Classpath
  Exception. The resolved `checker-compat-qual` JAR also contains
  `FormatUtil`, `UnitsTools`, and relocated AFU classes, so the complete JAR is
  not characterized as MIT-only. The Maven JAR and POM establish the shipped
  artifact and version; the fixed source commit establishes the upstream
  license text and source classification.
- Animal Sniffer tag `animal-sniffer-parent-1.14` resolves to commit
  `b73ef49e280a5153c518551aa6587eefeabe16fb`. The annotation source header
  states `Copyright (c) 2008 Kohsuke Kawaguchi and codehaus.org.` and carries
  the MIT text reproduced in `LICENSES/Animal-Sniffer-MIT.txt`. The Maven JAR
  does not include a standalone license file, so the versioned POM and fixed
  source commit are complementary evidence.
- The JSR305 1.3.9 source JAR contains `GuardedBy.java`, `Immutable.java`, and
  `NotThreadSafe.java` with `Copyright (c) 2005 Brian Goetz`, attribution to
  `http://www.jcip.net`, and Creative Commons Attribution 2.5 terms. The
  remaining artifact is Apache-2.0. PalmForge records this mixed classification
  in `LICENSES/JSR305-1.3.9-ATTRIBUTION.txt` and reproduces the complete CC BY
  2.5 legal code in `LICENSES/Creative-Commons-Attribution-2.5.txt`. No fixed
  upstream Git commit for this Maven release was established; the versioned
  source JAR and POM are the artifact-level evidence.
- J2ObjC annotations 1.1 source files state
  `Copyright 2012 Google Inc. All Rights Reserved.` and use Apache-2.0. The
  source JAR contains no standalone NOTICE. No fixed source-repository commit
  was established for the Maven 1.1 artifact, so the versioned source JAR and
  POM are the evidence boundary.

The CC BY 2.5 text was checked against Creative Commons' official legal code at
https://creativecommons.org/licenses/by/2.5/legalcode and the SPDX plain-text
representation at commit `5bf6d9610255540bfbee6890765a616042bf1e11`.

### Desugared JDK library

`com.android.tools:desugar_jdk_libs:1.1.5` is transformed into application DEX
code rather than appearing as an ordinary runtime JAR. Its Maven POM declares
GPL-2.0 with the Classpath Exception. Tag 1.1.5 resolves to commit
`793835fe272618b0086871ad70a1ffb80db749d1`.

All 220 Java source files compiled at that fixed commit carry GPL-2.0 with the
Classpath Exception. Their headers include copyrights from Oracle, IBM,
Taligent, Stephen Colebourne, Michael Nascimento Santos, and Google LLC. The
Maven JAR contains no standalone NOTICE. The POM identifies the released
artifact and license; the fixed commit supplies the source-level license and
copyright evidence, but the Maven repository does not publish an independent
artifact-to-commit attestation.

- https://dl.google.com/dl/android/maven2/com/android/tools/desugar_jdk_libs/1.1.5/desugar_jdk_libs-1.1.5.pom
- https://github.com/google/desugar_jdk_libs/tree/793835fe272618b0086871ad70a1ffb80db749d1

## Codex runtime provenance

| Field | Verified value |
| --- | --- |
| Repository | https://github.com/DioNanos/codex-termux |
| Release | https://github.com/DioNanos/codex-termux/releases/tag/v0.144.4 |
| Annotated tag target | `8e0bb6cbcaa566d717a7f1b279780fe37632fe25` |
| Asset | `mmmbuto-codex-cli-termux-0.144.4.tgz` |
| Asset download | https://github.com/DioNanos/codex-termux/releases/download/v0.144.4/mmmbuto-codex-cli-termux-0.144.4.tgz |
| GitHub asset API | https://api.github.com/repos/DioNanos/codex-termux/releases/assets/477711369 |
| Asset SHA-256 | `2743de31ba25637c72c366adbc12f57a6c2f1647b3c250ecb78ad54baa559bd8` |
| License | Apache-2.0 |

The GitHub Release API reports the same SHA-256 as
`runtime/sources.lock.json` and the locally cached archive. The source ref is:

https://github.com/DioNanos/codex-termux/tree/8e0bb6cbcaa566d717a7f1b279780fe37632fe25

The archive does not carry standalone license or NOTICE files. PalmForge adds
`LICENSES/Apache-2.0.txt` and `LICENSES/Codex-NOTICE.txt` to the generated
bootstrap under `share/doc/palmforge/`.

## Termux bootstrap provenance

### Artifact and source anchor

| Field | Verified value |
| --- | --- |
| Release tag | `bootstrap-2026.02.12-r1+apt.android-7` |
| Architecture | `aarch64` |
| Release page | https://github.com/termux/termux-packages/releases/tag/bootstrap-2026.02.12-r1%2Bapt.android-7 |
| Asset | `bootstrap-aarch64.zip` |
| Asset download | https://github.com/termux/termux-packages/releases/download/bootstrap-2026.02.12-r1%2Bapt.android-7/bootstrap-aarch64.zip |
| GitHub asset API | https://api.github.com/repos/termux/termux-packages/releases/assets/354486930 |
| Asset size | `30542758` bytes |
| GitHub asset SHA-256 | `ea2aeba8819e517db711f8c32369e89e7c52cee73e07930ff91185e1ab93f4f3` |
| Tag object type | Direct commit ref (lightweight tag) |
| Tag target | `4f7f86a4159a3f1b90ab839f8cd9be8c301138a5` |
| Commit page | https://github.com/termux/termux-packages/commit/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5 |
| Exact source archive | https://github.com/termux/termux-packages/archive/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5.tar.gz |

The GitHub Release API's asset digest, `runtime/sources.lock.json`, and the
locally cached upstream ZIP all contain the same SHA-256. This proves the stock
archive identity used by PalmForge.

### Upstream generation chain

The exact tag commit contains all three relevant build anchors:

1. The release workflow runs `scripts/generate-bootstraps.sh` for each
   architecture and publishes the generated ZIPs under a newly created
   `bootstrap-YYYY.MM.DD-rN+apt.android-7` tag.
2. `scripts/generate-bootstraps.sh` uses
   `https://packages-cf.termux.dev/apt/termux-main`, recursively downloads the
   selected packages and dependencies, extracts package control metadata into
   `var/lib/dpkg/status`, and creates `bootstrap-aarch64.zip`.
3. The release's lightweight tag points directly to the commit containing that
   workflow and generator.

Exact files:

- https://github.com/termux/termux-packages/blob/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/.github/workflows/bootstrap_archives.yml
- https://github.com/termux/termux-packages/blob/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/scripts/generate-bootstraps.sh
- https://github.com/termux/termux-packages/blob/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/scripts/build-bootstraps.sh

### Embedded Termux package manifest

The table below comes from the verified upstream archive's
`var/lib/dpkg/status`. Each recipe link is pinned to the release tag's exact
commit. The license column reproduces that recipe's `TERMUX_PKG_LICENSE`
declaration verbatim; it is not a new legal interpretation. Recipe directories
also contain Termux patches and either the upstream source URL and checksum or
the source files used directly by the recipe.

| Binary package(s) | Installed version(s) | Pinned recipe directory | Recipe license declaration |
| --- | --- | --- | --- |
| `pcre2` | 10.47 | [packages/pcre2](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/pcre2) | BSD 3-Clause |
| `libandroid-selinux` | 14.0.0.11-1 | [packages/libandroid-selinux](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/libandroid-selinux) | Public Domain |
| `libandroid-support` | 29-1 | [packages/libandroid-support](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/libandroid-support) | Apache-2.0, MIT |
| `libc++` | 29 | [packages/libc++](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/libc%2B%2B) | NCSA |
| `libgmp` | 6.3.0-2 | [packages/libgmp](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/libgmp) | LGPL-3.0 |
| `libiconv` | 1.18-1 | [packages/libiconv](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/libiconv) | LGPL-2.1, GPL-3.0 |
| `ca-certificates` | 1:2025.12.02 | [packages/ca-certificates](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/ca-certificates) | MPL-2.0 |
| `zlib` | 1.3.1-1 | [packages/zlib](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/zlib) | ZLIB |
| `openssl` | 1:3.6.1 | [packages/openssl](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/openssl) | Apache-2.0 |
| `coreutils` | 9.9 | [packages/coreutils](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/coreutils) | GPL-3.0 |
| `libbz2`, `bzip2` | 1.0.8-8 | [packages/libbz2](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/libbz2) | BSD |
| `diffutils` | 3.12-2 | [packages/diffutils](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/diffutils) | GPL-3.0 |
| `gzip` | 1.14-1 | [packages/gzip](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/gzip) | GPL-3.0 |
| `ncurses` | 6.6.20260124+really6.5.20250830 | [packages/ncurses](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/ncurses) | MIT |
| `less` | 692 | [packages/less](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/less) | GPL-3.0, custom |
| `liblzma`, `xz-utils` | 5.8.2 | [packages/liblzma](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/liblzma) | LGPL-2.1, GPL-2.0, GPL-3.0 |
| `libmd` | 1.1.0-1 | [packages/libmd](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/libmd) | custom |
| `attr` | 2.5.2-1 | [packages/attr](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/attr) | GPL-2.0 |
| `libacl` | 2.3.2 | [packages/libacl](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/libacl) | LGPL-2.1, GPL-2.0 |
| `libandroid-glob` | 0.6-3 | [packages/libandroid-glob](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/libandroid-glob) | BSD 3-Clause |
| `tar` | 1.35-2 | [packages/tar](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/tar) | GPL-3.0 |
| `zstd` | 1.5.7-1 | [packages/zstd](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/zstd) | GPL-2.0 |
| `dpkg` | 1.22.6-5 | [packages/dpkg](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/dpkg) | GPL-2.0 |
| `findutils` | 4.10.0-1 | [packages/findutils](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/findutils) | GPL-3.0 |
| `libgpg-error` | 1.58 | [packages/libgpg-error](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/libgpg-error) | LGPL-2.1 |
| `libassuan` | 3.0.2-1 | [packages/libassuan](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/libassuan) | GPL-2.0 |
| `libgcrypt` | 1.11.2-1 | [packages/libgcrypt](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/libgcrypt) | GPL-2.0, LGPL-2.1, BSD 3-Clause, MIT, Public Domain |
| `libnpth` | 1.6-3 | [packages/libnpth](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/libnpth) | LGPL-2.0 |
| `gpgv` | 2.5.17 | [packages/gnupg](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/gnupg) | GPL-3.0 |
| `grep` | 3.12-3 | [packages/grep](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/grep) | GPL-3.0 |
| `libnettle` | 4.0+really3.10.2 | [packages/libnettle](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/libnettle) | GPL-2.0, LGPL-3.0 |
| `libunistring` | 1.3-1 | [packages/libunistring](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/libunistring) | LGPL-3.0, GPL-2.0 |
| `libidn2` | 2.3.8-1 | [packages/libidn2](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/libidn2) | LGPL-3.0, GPL-2.0, GPL-3.0 |
| `libevent` | 2.1.12-3 | [packages/libevent](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/libevent) | BSD 3-Clause |
| `libnghttp2` | 1.68.0-1 | [packages/libnghttp2](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/libnghttp2) | MIT |
| `libngtcp2` | 1.20.0 | [packages/libngtcp2](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/libngtcp2) | MIT |
| `resolv-conf` | 1.3 | [packages/resolv-conf](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/resolv-conf) | Public Domain |
| `libunbound` | 1.24.2-1 | [packages/libunbound](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/libunbound) | BSD 3-Clause |
| `libgnutls` | 3.8.11 | [packages/libgnutls](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/libgnutls) | LGPL-2.1, GPL-3.0 |
| `liblz4` | 1.10.0-1 | [packages/liblz4](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/liblz4) | GPL-2.0 |
| `sed` | 4.9-2 | [packages/sed](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/sed) | GPL-3.0 |
| `termux-keyring` | 3.13 | [packages/termux-keyring](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/termux-keyring) | Apache-2.0 |
| `termux-licenses` | 2.1 | [packages/termux-licenses](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/termux-licenses) | GPL-3.0 |
| `xxhash` | 0.8.3-1 | [packages/xxhash](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/xxhash) | BSD, GPL-2.0 |
| `apt` | 2.8.1-2 | [packages/apt](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/apt) | GPL-2.0 |
| `readline` | 8.3.1-2 | [packages/readline](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/readline) | GPL-3.0 |
| `libnghttp3` | 1.15.0 | [packages/libnghttp3](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/libnghttp3) | MIT |
| `libssh2` | 1.11.1-1 | [packages/libssh2](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/libssh2) | BSD 3-Clause |
| `libcurl`, `curl` | 8.18.0-1 | [packages/libcurl](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/libcurl) | MIT |
| `dash` | 0.5.12-2 | [packages/dash](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/dash) | BSD 3-Clause |
| `libmpfr` | 4.2.1-1 | [packages/libmpfr](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/libmpfr) | LGPL-3.0 |
| `gawk` | 5.3.1-2 | [packages/gawk](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/gawk) | GPL-3.0 |
| `procps` | 3.3.17-6 | [packages/procps](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/procps) | LGPL-2.0 |
| `psmisc` | 23.7-1 | [packages/psmisc](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/psmisc) | GPL-2.0 |
| `termux-am` | 0.8.0-2 | [packages/termux-am](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/termux-am) | Apache-2.0 |
| `termux-am-socket` | 1.5.0-1 | [packages/termux-am-socket](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/termux-am-socket) | GPL-3.0 |
| `termux-core` | 0.4.0-1 | [packages/termux-core](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/termux-core) | MIT |
| `termux-exec` | 1:2.4.0-1 | [packages/termux-exec](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/termux-exec) | Apache-2.0 |
| `libandroid-posix-semaphore` | 0.1-4 | [packages/libandroid-posix-semaphore](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/libandroid-posix-semaphore) | MIT |
| `libcap-ng` | 2:0.9 | [packages/libcap-ng](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/libcap-ng) | LGPL-2.1 |
| `libsmartcols`, `util-linux` | 2.41.2-1 | [packages/util-linux](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/util-linux) | GPL-3.0-or-later, GPL-2.0-or-later, LGPL-2.1-or-later, BSD 3-Clause, BSD, ISC |
| `dialog` | 1.3-20240307-1 | [packages/dialog](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/dialog) | LGPL-2.1 |
| `termux-tools` | 1.46.0+really1.45.0-1 | [packages/termux-tools](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/termux-tools) | GPL-3.0 |
| `bash` | 5.3.9 | [packages/bash](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/bash) | GPL-3.0 |
| `command-not-found` | 3.2-16 | [packages/command-not-found](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/command-not-found) | Apache-2.0 |
| `ed` | 1.22.5 | [packages/ed](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/ed) | GPL-2.0 |
| `debianutils` | 5.23.2-1 | [packages/debianutils](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/debianutils) | GPL-2.0 |
| `dos2unix` | 7.5.2-1 | [packages/dos2unix](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/dos2unix) | BSD 2-Clause |
| `inetutils` | 2.6-1 | [packages/inetutils](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/inetutils) | GPL-3.0 |
| `libtirpc` | 1.3.7-1 | [packages/libtirpc](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/libtirpc) | BSD |
| `lsof` | 4.99.5-2 | [packages/lsof](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/lsof) | custom |
| `nano` | 8.7.1 | [packages/nano](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/nano) | GPL-3.0 |
| `net-tools` | 2.10.0-1 | [packages/net-tools](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/net-tools) | GPL-2.0 |
| `patch` | 2.8-1 | [packages/patch](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/patch) | GPL-2.0 |
| `unzip` | 6.0-10 | [packages/unzip](https://github.com/termux/termux-packages/tree/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5/packages/unzip) | BSD |

The package list contains 79 binary package records represented by 75 source
recipe directories. Split packages account for the difference.

### Provenance limits

The following facts are verified:

- The stock ZIP is byte-identical to GitHub Release asset `354486930`.
- The release tag resolves to the exact source commit documented above.
- The release workflow at that commit invokes the documented generator.
- The ZIP's embedded package names and versions match the recipe versions at
  that commit after applying recipe revisions and split-package rules.
- Recipe source tarballs are normally pinned by `TERMUX_PKG_SHA256`, and local
  source files and Termux patches are fixed by the commit hash.

The following stronger claims cannot be proved from the published release
alone:

- `generate-bootstraps.sh` downloads `.deb` files over HTTPS but does not check
  the `SHA256` field from the downloaded APT `Packages` indexes. The release
  does not retain those exact index files or a per-`.deb` digest manifest.
- Therefore, the tag and matching recipes are the best verifiable source
  anchors, but they are not a cryptographic attestation that every released
  `.deb` was built from that exact checkout.
- The `libandroid-selinux` recipe clones Android tag
  `android-14.0.0_r11` with `TERMUX_PKG_SHA256=SKIP_CHECKSUM`; the audit host
  could not independently resolve `android.googlesource.com` to record the tag
  commit.
- The `dpkg` recipe uses Salsa tag `1.22.6` without a tarball checksum. That tag
  resolved during this audit to commit
  `8d410677b20d9c3f8f872f417e07a8918888cb6d`.

A future release pipeline should archive the exact APT `Packages` indexes,
verify each package digest before extraction, and publish a package-to-source
manifest with the bootstrap asset.

## Distribution boundary

`scripts/prepare_bootstrap.py` treats every file listed in its explicit
`DISTRIBUTION_FILES` mapping as a build input, includes each file in the input
digest, writes it under `share/doc/palmforge/`, and rejects a generated
bootstrap that omits any required entry. This includes every repository-level
file under `LICENSES/`, the project-level `LICENSE.md`, the top-level `NOTICE`
and `THIRD_PARTY_NOTICES.md`, and this source-provenance document. Because the
generated bootstrap is embedded in the APK, these materials accompany the
standalone APK and are available in the extracted runtime under
`share/doc/palmforge/`. The Termux bootstrap's own package license material is
also preserved in place.

These embedded texts are distribution artifacts, not an in-app license viewer.
Their inclusion does not replace any applicable corresponding-source delivery
or written-offer obligation for GPL-covered components.

This audit documents provenance and retained notices; it does not replace a
release-specific legal review or the GPL offer/source-delivery process.

## Build and test-only tools

These dependencies are not shipped as ordinary release runtime libraries:

| Component | Version | License/source |
| --- | --- | --- |
| Android Gradle Plugin | 8.13.2 | Apache-2.0; https://developer.android.com/build/releases/gradle-plugin |
| Gradle wrapper | 9.2.1 | Apache-2.0; https://github.com/gradle/gradle/tree/v9.2.1 |
| JUnit | 4.13.2 | EPL-1.0; https://repo.maven.apache.org/maven2/junit/junit/4.13.2/junit-4.13.2.pom |
| Robolectric | 4.10 | MIT; https://github.com/robolectric/robolectric/releases/tag/robolectric-4.10 |
| AndroidX test JUnit | 1.1.5 | Apache-2.0; https://dl.google.com/dl/android/maven2/androidx/test/ext/junit/1.1.5/junit-1.1.5.pom |

Test-only transitive dependencies are intentionally excluded from the shipped
runtime notice inventory. Source distributions remain subject to the license
terms attached to those tools and artifacts.

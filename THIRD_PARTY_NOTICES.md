# Third-Party Notices

This file covers code and binary components distributed with PalmForge. Exact
source and artifact provenance, including the complete Termux bootstrap package
manifest, is recorded in [docs/DEPENDENCY_SOURCES.md](docs/DEPENDENCY_SOURCES.md).

## Termux app-derived code

PalmForge is based on Termux app commit
`3df69d1da197dd9bd71a3bafd902dffd720576b4`. Termux app is distributed under
GPL-3.0-only, with component exceptions documented in its source tree and in
the inherited module license files.

Source: https://github.com/termux/termux-app/tree/3df69d1da197dd9bd71a3bafd902dffd720576b4

The complete GPL-3.0-only text is in
[LICENSES/GPL-3.0-only.txt](LICENSES/GPL-3.0-only.txt).

## Termux bootstrap and packages

PalmForge starts from the official Termux ARM64 bootstrap release
`bootstrap-2026.02.12-r1+apt.android-7`. The official release asset digest is:

`sha256:ea2aeba8819e517db711f8c32369e89e7c52cee73e07930ff91185e1ab93f4f3`

The release tag resolves to Termux packages commit
`4f7f86a4159a3f1b90ab839f8cd9be8c301138a5`. PalmForge preserves the
bootstrap's package metadata, common license texts, package-specific copyright
files, and package-specific license files while relocating the application
prefix and adding the Codex runtime.

Sources and verification:

- https://github.com/termux/termux-packages/releases/tag/bootstrap-2026.02.12-r1%2Bapt.android-7
- https://github.com/termux/termux-packages/commit/4f7f86a4159a3f1b90ab839f8cd9be8c301138a5
- [docs/DEPENDENCY_SOURCES.md](docs/DEPENDENCY_SOURCES.md#termux-bootstrap-provenance)

The embedded packages use multiple licenses. Their exact versions, producing
recipes, and verbatim `TERMUX_PKG_LICENSE` declarations are listed in
[docs/DEPENDENCY_SOURCES.md](docs/DEPENDENCY_SOURCES.md#embedded-termux-package-manifest).

## Codex CLI and Codex Termux

The generated bootstrap includes Codex Termux v0.144.4 from commit
`8e0bb6cbcaa566d717a7f1b279780fe37632fe25`. Its official release artifact
digest is:

`sha256:2743de31ba25637c72c366adbc12f57a6c2f1647b3c250ecb78ad54baa559bd8`

Codex and the Android/Termux compatibility work are licensed under
Apache-2.0. The complete Apache-2.0 text is in
[LICENSES/Apache-2.0.txt](LICENSES/Apache-2.0.txt). The upstream attribution,
including the Ratatui attribution, is preserved in
[LICENSES/Codex-NOTICE.txt](LICENSES/Codex-NOTICE.txt).

Sources:

- https://github.com/openai/codex
- https://github.com/DioNanos/codex-termux/tree/8e0bb6cbcaa566d717a7f1b279780fe37632fe25
- https://github.com/DioNanos/codex-termux/releases/tag/v0.144.4

## Android runtime dependencies

The release runtime classpath was resolved from the checked-in Gradle build
files. The principal shipped dependency families are:

| Component | Version | License | Source or license evidence |
| --- | --- | --- | --- |
| AndroidX libraries | Declared versions from 1.0.0 through 2.6.2; direct pins are listed in `docs/DEPENDENCY_SOURCES.md` | Apache-2.0 | https://github.com/androidx/androidx |
| Material Components for Android | 1.12.0 | Apache-2.0 | https://github.com/material-components/material-components-android/releases/tag/1.12.0 |
| Guava and `listenablefuture` | 24.1-jre and 9999.0-empty-to-avoid-conflict-with-guava | Apache-2.0 | https://repo.maven.apache.org/maven2/com/google/guava/guava-parent/24.1-jre/guava-parent-24.1-jre.pom |
| Markwon (`core`, `ext-strikethrough`, `linkify`, `recycler`) | 4.6.2 | Apache-2.0 | https://github.com/noties/Markwon/tree/6f8b8e71f57ffd9b25cc02f99a301b4f06550f77 |
| CommonMark Java and GFM strikethrough extension | 0.13.0 | BSD-2-Clause | [LICENSES/CommonMark-BSD-2-Clause.txt](LICENSES/CommonMark-BSD-2-Clause.txt) |
| Apache Commons IO | 2.5 | Apache-2.0 | [LICENSES/Commons-IO-LICENSE.txt](LICENSES/Commons-IO-LICENSE.txt) and [LICENSES/Commons-IO-NOTICE.txt](LICENSES/Commons-IO-NOTICE.txt) |
| Android Hidden API Bypass | 6.1 | Apache-2.0 | https://github.com/LSPosed/AndroidHiddenApiBypass/tree/71aaad4ce558530b4788da67d0e3d9bb3596e9d3 |
| Termux AM library | v2.0.0 | Apache-2.0 | https://github.com/termux/termux-am-library/tree/d979ee308d52c59c6265ed9d9e254c97702ee4fb |
| Kotlin standard library and kotlinx.coroutines | 1.8.22 and 1.6.4 | Apache-2.0 | Versioned Maven POMs are linked from `docs/DEPENDENCY_SOURCES.md` |
| Checker compatibility annotations | 2.0.0 | Mixed: MIT and GPL-2.0 with Classpath Exception | [LICENSES/Checker-Framework-2.0.0-LICENSE.txt](LICENSES/Checker-Framework-2.0.0-LICENSE.txt) |
| Animal Sniffer annotations | 1.14 | MIT | [LICENSES/Animal-Sniffer-MIT.txt](LICENSES/Animal-Sniffer-MIT.txt) |
| JSR-305 | 1.3.9 | Apache-2.0, with three Java Concurrency in Practice annotation files under CC BY 2.5 | [LICENSES/JSR305-1.3.9-ATTRIBUTION.txt](LICENSES/JSR305-1.3.9-ATTRIBUTION.txt) and [LICENSES/Creative-Commons-Attribution-2.5.txt](LICENSES/Creative-Commons-Attribution-2.5.txt) |
| Error Prone and JetBrains annotations | 2.15.0 and 13.0 | Apache-2.0 | Versioned Maven POM evidence is linked from `docs/DEPENDENCY_SOURCES.md` |
| J2ObjC annotations | 1.1 | Apache-2.0 | Versioned Maven source JAR and POM evidence is recorded in `docs/DEPENDENCY_SOURCES.md` |
| Desugar JDK libraries | 1.1.5 | GPL-2.0-with-Classpath-exception | [LICENSES/GPL-2.0-with-Classpath-exception.txt](LICENSES/GPL-2.0-with-Classpath-exception.txt) |

Apache Commons IO's JAR license and NOTICE files are reproduced verbatim in
`LICENSES/Commons-IO-LICENSE.txt` and `LICENSES/Commons-IO-NOTICE.txt`. The
NOTICE attribution is also included in the top-level `NOTICE` file.

Animal Sniffer 1.14 source headers state:
`Copyright (c) 2008 Kohsuke Kawaguchi and codehaus.org.` The component-specific
MIT terms are reproduced in `LICENSES/Animal-Sniffer-MIT.txt`.

Checker Framework 2.0.0 does not classify the complete
`checker-compat-qual` JAR as MIT. Its upstream license identifies annotations
and specific utility classes as MIT and generally licenses the remaining
framework under GPL-2.0 with the Classpath Exception. Because the resolved JAR
also contains `FormatUtil`, `UnitsTools`, and relocated AFU classes, PalmForge
reproduces that version's complete upstream `LICENSE.txt` in
`LICENSES/Checker-Framework-2.0.0-LICENSE.txt`.

JSR305 1.3.9 includes `GuardedBy.java`, `Immutable.java`, and
`NotThreadSafe.java`, each bearing `Copyright (c) 2005 Brian Goetz` and CC BY
2.5 terms. The PalmForge-compiled attribution and complete license text are in
`LICENSES/JSR305-1.3.9-ATTRIBUTION.txt` and
`LICENSES/Creative-Commons-Attribution-2.5.txt`.

The J2ObjC annotations 1.1 source JAR states
`Copyright 2012 Google Inc. All Rights Reserved.` and uses Apache-2.0. It does
not contain a standalone upstream NOTICE file.

The 220 Java source files compiled for desugar JDK libraries 1.1.5 carry
GPL-2.0 with the Classpath Exception. Their source headers include copyrights
from Oracle, IBM, Taligent, Stephen Colebourne, Michael Nascimento Santos, and
Google LLC. The Maven JAR does not contain a standalone upstream NOTICE file.

## Inherited local modules

`terminal-emulator` and `terminal-view` contain Apache-2.0 code derived from
Android Terminal Emulator. `termux-shared` is primarily MIT-licensed and has
GPL-3.0-only, GPL-2.0-with-Classpath-exception, and Apache-2.0 exceptions. See
[termux-shared/LICENSE.md](termux-shared/LICENSE.md),
[LICENSES/MIT.txt](LICENSES/MIT.txt), and
[LICENSES/GPL-2.0-with-Classpath-exception.txt](LICENSES/GPL-2.0-with-Classpath-exception.txt).

## Build- and test-only dependencies

Android Gradle Plugin 8.13.2, JUnit 4.13.2, Robolectric 4.10, and AndroidX test
libraries are used to build or test PalmForge and are not packaged as release
runtime libraries. Their provenance is recorded separately in
[docs/DEPENDENCY_SOURCES.md](docs/DEPENDENCY_SOURCES.md#build-and-test-only-tools).

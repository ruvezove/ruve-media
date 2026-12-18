# Ruve Media Android Preview 0.1.34: third-party notices

The release runtime inventory lists the resolved Maven coordinates, checksums,
license declarations and original notice paths for each of the 65 artifacts.
It does not include user data, build paths, signing material or executable
dependencies. Files in archive-notices/ are the original embedded notices
found in those artifacts, including SLF4J and AndroidX notices. The accompanying
primary-licenses/ files identify upstream legal terms and recorded provenance.

- AndroidX components are covered by AndroidX-LICENSE.txt and any additional
  original notices in archive-notices/. Native graphics-path 1.0.1 comes from
  the same published AndroidX AAR, not an individually distributed SDK part.
- Kotlin stdlib, Coroutines, ZXing, SSHJ, asn-one, JSpecify, JetBrains annotations
  and Guava ListenableFuture use Apache-2.0 according to the resolved package
  metadata; full Apache text and available specific attributions are included.
- SLF4J API 2.0.17 uses MIT; its exact archived license is included.
- bcprov, bcpkix and bcutil are all fixed at the same official Java release,
  1.87. Bouncy-Castle-1.87-LICENSE.html is the upstream release license. Maven
  checksums for the three actual runtime JARs are recorded separately.

The notices are available in the APK under assets/open-source-notices/ and
may accompany the APK as a separate copy. This does not grant a project-wide
license or a right to redistribute unrelated SDK components. The downloadable
APK is still subject to release approval. No runtime signing key is included.

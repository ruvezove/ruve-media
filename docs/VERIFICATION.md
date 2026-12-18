# Verification snapshot

- Public source candidate checked against three exact source archives (see SOURCE-PROVENANCE).
- The clean source Windows build is tested independently from an installed bridge. The vendored Go helper rebuild matched the verified release hash; Windows EXE bytes need not match across toolchain paths.
- Windows 0.1.34 release tests: 199 automated checks. Bulk consent is local, explicit, pair-bound, and excludes SFTP even with a synthetic active lease. An existing Android downgrade/upgrade was not required by these tests.
- Android 0.1.33 release inputs: Gradle Kotlin/Java/manifest pipeline, tests and lint; 221 JVM and four source-integration checks in the original release staging. The artifact manifest records known packaged ABIs, not physical-device tests across architectures.
- Native contact/notification tests used synthetic fixtures only. Production YASB Contacts is not enabled. No transfers, real notifications, app updates or changes to device permissions are performed by these checks.
- A source-only publishing decision is separate from approval to add binary assets. License and notices checks apply to the actual final distribution.


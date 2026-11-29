# Security

## Reporting a problem

Please report a security or privacy problem privately through GitHub's "Report a vulnerability" form of this repository (Security tab),
not in a public issue. Include the Taen version, the phone and Android version, the steps to reproduce and what you expected.

You should get an answer within two weeks. A fix is released as a new signed version with a note in the release text; you are credited
unless you ask not to be.

## Scope

In scope: anything that breaks a rule in `INVARIANTS.md` or a statement in `PRIVACY.md`, for example typed text reaching a log, a file
or the network, user data stored in plain text, a password field being learned, the app lock or the self-destruct not doing what is
described, or a downloaded file being used without its pinned hash.

Out of scope: what `PRIVACY.md` lists under "What a keyboard cannot protect against" (the target app, accessibility services, root,
adb, the phone maker's own clipboard or content capture), and builds that were changed or signed by someone else.

## Verifying a release

Build the same commit with `make verify-repro` or `tools/build-linux.sh` and compare the SHA-256 of the unsigned APK with the published
`SHA256SUMS`; the signed APK differs only by its signature block (`BUILDING.md`, sections 5 and 6).

## Dependencies

Before a release the components of `gradle/verification-metadata.xml` are looked up in the OSV database. What the APK holds is the release runtime
classpath (`./gradlew :app:dependencies --configuration releaseRuntimeClasspath`): the AndroidX and Compose libraries, Kotlin, Bouncy Castle (Argon2id
only), ONNX Runtime and two small Compose libraries. Advisories are sorted into: fixed in what ships, in what ships without a fix, and build tooling only
(Android Gradle plugin, lint, the Kotlin Gradle plugin: Netty, Guava, commons-lang3, httpclient, jose4j, jdom2, bcpkix and Bouncy Castle 1.79 of the
signing tools), which never runs on the phone. 2.0.8: 98 findings before; the 5 of the shipped Bouncy Castle 1.81 (parts of the library the APK does not
contain: FrodoKEM, GOST CTR, LDAP and certificate name checks, ASN.1 parsing) are fixed by the update to 1.87; 93 remain, all build tooling. ONNX Runtime
stays at 1.27.0: the newer AARs declare the INTERNET permission (`INVARIANTS.md`, P1 and P20).

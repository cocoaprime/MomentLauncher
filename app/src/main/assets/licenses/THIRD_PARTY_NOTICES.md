# Third-party notices

Moment Launcher’s original source is distributed under [GPL version 3 or later](LICENSE). Third-party components retain their own licences. The [Apache License 2.0](app/src/main/assets/licenses/Apache-2.0.txt) covers the libraries below.

| Component | Attribution |
| --- | --- |
| [AndroidX](https://android.googlesource.com/platform/frameworks/support/), including Jetpack Compose, Material 3, Activity, Lifecycle, Core, Saved State and related Android libraries | The Android Open Source Project and contributors |
| [Kotlin standard library](https://github.com/JetBrains/kotlin), [coroutines](https://github.com/Kotlin/kotlinx.coroutines), [serialization](https://github.com/Kotlin/kotlinx.serialization) and [annotations](https://github.com/JetBrains/java-annotations) | JetBrains and contributors |
| [Guava ListenableFuture](https://github.com/google/guava) | Google and contributors |
| [JSpecify](https://github.com/jspecify/jspecify) | The JSpecify Authors |

The repository includes the [Gradle Wrapper](https://github.com/gradle/gradle) under Apache 2.0. The wrapper is a build tool. For the resolved runtime modules and versions use `./gradlew :app:dependencies --configuration releaseRuntimeClasspath`.

RoMM and external emulators are independent projects. Moment communicates with them through their interfaces. Their software, game files, system firmware and keys are not bundled with Moment.

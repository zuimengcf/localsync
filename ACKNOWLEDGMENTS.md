# Acknowledgments / 开源致谢

LocalSync is built on top of excellent open-source projects. We are grateful to their authors and communities.

## Third-party libraries

| Project | License | Used for |
|---|---|---|
| [Gson](https://github.com/google/gson) | Apache-2.0 | JSON serialization for the sync protocol |
| [ZXing](https://github.com/zxing/zxing) | Apache-2.0 | QR code generation / scanning for pairing |
| [Jetpack Compose / AndroidX](https://developer.android.com/jetpack) | Apache-2.0 | Android UI toolkit, CameraX, Lifecycle |
| [kotlinx.coroutines](https://github.com/Kotlin/kotlinx.coroutines) | Apache-2.0 | Async concurrency on all platforms |
| [Compose Multiplatform / Skiko](https://github.com/JetBrains/compose-multiplatform) | Apache-2.0 | Desktop GUI |
| [sqlite-jdbc](https://github.com/xerial/sqlite-jdbc) | Apache-2.0 | Desktop SQLite storage |
| [JUnit](https://junit.org) | EPL-1.0 | Unit testing |

## Protocol compatibility

The quick-send feature implements the wire protocol of [LocalSend](https://localsend.org) (protocol v2),
which is an open standard. No source code from the LocalSend project is used; the protocol handling here
is an independent implementation, written so LocalSync can interoperate with official LocalSend clients.

The sync engine (HLC clocks, version vectors, tombstone merge) is an original design; historical design
notes are kept out of the repository on purpose.

## License

Copyright (c) 2026 zuimengcf. All rights reserved unless a LICENSE file is added.

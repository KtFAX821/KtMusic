# Third-Party Open-Source Notices

KtMusic uses the following third-party open-source libraries. All libraries listed below are distributed under the **Apache License, Version 2.0** (`http://www.apache.org/licenses/LICENSE-2.0`).

## AndroidX & Jetpack (Google)

- **Jetpack Compose** (`androidx.compose.ui`, `foundation`, `material`, `material3`, `animation`, `runtime`)
  - Copyright The Android Open Source Project
  - License: Apache-2.0
- **AndroidX Media3 (ExoPlayer)** (`androidx.media3:*`, version `1.5.0`) & `androidx.media`
  - Copyright The Android Open Source Project
  - License: Apache-2.0
- **AndroidX Core, Activity, Lifecycle, Navigation, SavedState** (`androidx.core`, `androidx.activity`, `androidx.lifecycle`, `androidx.navigation`, `androidx.savedstate`)
  - Copyright The Android Open Source Project
  - License: Apache-2.0
- **AndroidX DataStore** (`androidx.datastore:datastore-preferences`, `datastore-core`, incl. `libdatastore_shared_counter.so`)
  - Copyright The Android Open Source Project
  - License: Apache-2.0
- **AndroidX Security Crypto** (`androidx.security:security-crypto`)
  - Copyright The Android Open Source Project
  - License: Apache-2.0
- **AndroidX WebKit** (`androidx.webkit`, `org.chromium.support_lib_boundary`)
  - Copyright The Android Open Source Project / The Chromium Authors
  - License: Apache-2.0
- **Other AndroidX Libraries** (`androidx.graphics:graphics-path` incl. `libandroidx.graphics.path.so`, `androidx.exifinterface`, `androidx.emoji2`, `androidx.recyclerview`, `androidx.profileinstaller`, `androidx.startup`, `androidx.appcompat`, `androidx.collection`, `androidx.annotation`, `androidx.concurrent`, `androidx.tracing`, `androidx.vectordrawable`)
  - Copyright The Android Open Source Project
  - License: Apache-2.0

## Kotlin & JetBrains

- **Kotlin Standard Library** (`org.jetbrains.kotlin:kotlin-stdlib`)
  - Copyright JetBrains s.r.o. and Kotlin Programming Language contributors
  - License: Apache-2.0
- **Kotlinx Coroutines** (`org.jetbrains.kotlinx:kotlinx-coroutines-core`, `kotlinx-coroutines-android`)
  - Copyright JetBrains s.r.o.
  - License: Apache-2.0
- **Kotlinx Serialization** (`org.jetbrains.kotlinx:kotlinx-serialization-json`)
  - Copyright JetBrains s.r.o.
  - License: Apache-2.0
- **JetBrains Java Annotations** (`org.jetbrains:annotations`)
  - Copyright JetBrains s.r.o.
  - License: Apache-2.0

## Networking, Image Loading & Utilities

- **OkHttp** (`com.squareup.okhttp3:okhttp`, version `4.12.0`)
  - Copyright Square, Inc.
  - License: Apache-2.0
- **Okio** (`com.squareup.okio:okio`)
  - Copyright Square, Inc.
  - License: Apache-2.0
- **Coil** (`io.coil-kt:coil`, `io.coil-kt:coil-compose`)
  - Copyright Coil Contributors
  - License: Apache-2.0
- **Google Accompanist Drawable Painter** (`com.google.accompanist:accompanist-drawablepainter`)
  - Copyright Google LLC
  - License: Apache-2.0
- **Google Gson** (`com.google.code.gson:gson`)
  - Copyright Google Inc.
  - License: Apache-2.0
- **Google Guava** (`com.google.guava:guava`)
  - Copyright The Guava Authors
  - License: Apache-2.0
- **Google Tink** (`com.google.crypto.tink:tink-android`)
  - Copyright Google LLC
  - License: Apache-2.0

## Reference Implementations & Inspirations

- **Lyricify Lyrics Helper** (`https://github.com/WXRIW/Lyricify-Lyrics-Helper`)
  - Portions of the QRC decryption logic (`QrcDes.kt`) are ported from `Decrypter/Qrc/Decrypter.cs` and `Decrypter/Qrc/DESHelper.cs`.
  - Copyright WXRIW / Lyricify Contributors
  - License: Apache-2.0
- **Apple Music-like Lyrics (AMLL)** (`https://github.com/amll-dev/applemusic-like-lyrics`)
  - Visual style inspiration for the independently written Jetpack Compose fluid lyric view (`AmllLyrics.kt`).

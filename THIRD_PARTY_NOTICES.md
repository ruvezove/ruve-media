# Сторонние компоненты и лицензии

Этот файл не лицензирует Ruve Media и не заменяет условия или полные тексты сторонних лицензий. Исходники проекта не объявлены открытой лицензией в этом снимке.

## Go SFTP

Лицензии vendored модулей сохранены в `sftp/vendor/`:

- [github.com/pkg/sftp v1.13.13](https://github.com/pkg/sftp/tree/v1.13.13) — BSD-2-Clause. Изменения Ruve: ограничитель путей перед нормализацией и число открытых дескрипторов в read-only режиме.
- [github.com/kr/fs v0.1.0](https://github.com/kr/fs/tree/v0.1.0) — BSD-3-Clause.
- [golang.org/x/crypto v0.62.0](https://pkg.go.dev/golang.org/x/crypto@v0.62.0) и [golang.org/x/sys v0.51.0](https://pkg.go.dev/golang.org/x/sys@v0.51.0) — BSD-3-Clause, с отдельными PATENTS.
- [Go](https://go.dev/LICENSE) — лицензия стандартной библиотеки и условия Go toolchain; для скомпонованного helper нужны соответствующие уведомления версии 1.27.5. Копии находятся в `third-party/go-runtime/`.
  
## Windows

- [QRCoder 1.6.0](https://www.nuget.org/packages/QRCoder/1.6.0) — MIT, используется маркировка QR при сопряжении. Текст лицензии находится в `third-party/qrcoder/`.
- Пакеты .NET 10, Windows Desktop и ASP.NET Core: [отдельные условия Windows runtime](https://github.com/dotnet/core/blob/main/license-information-windows.md). Проверенный SDK 10.0.405; runtime packs 10.0.16. Подключённый Windows SDK projection: [Microsoft.Windows.SDK.NET.Ref 10.0.19041.57](https://www.nuget.org/packages/Microsoft.Windows.SDK.NET.Ref/10.0.19041.57), [Windows SDK license](https://learn.microsoft.com/legal/windows-sdk/license). Подписанный поставщиком SDK пакет должен получаться у поставщика, не храниться здесь.

## Android

- [AndroidX](https://developer.android.com/jetpack/androidx), Compose BOM 2025.05.01, Activity Compose 1.10.1, [Kotlin 2.1.21](https://github.com/JetBrains/kotlin) — преимущественно Apache-2.0; полный runtime inventory должен проверяться для собранного APK. AndroidX Graphics Path содержит native компоненты.
- [ZXing Core 3.5.4](https://github.com/zxing/zxing/tree/zxing-3.5.4) — Apache-2.0. Уведомления сохранены в `android/app/src/main/assets`.
- [SSHJ 0.40.0](https://github.com/hierynomus/sshj/releases/tag/v0.40.0) — Apache-2.0. Точные транзитивные runtime компоненты: [Bouncy Castle](https://www.bouncycastle.org/about/license/) bcprov/bcutil 1.80.2 и bcpkix 1.80 (Bouncy Castle Licence), [SLF4J API 2.0.17](https://www.slf4j.org/license.html) (MIT), [asn-one 0.6.0](https://github.com/hierynomus/asn-one) и [JSpecify 1.0.0](https://jspecify.dev/) (Apache-2.0). Перед опубликованием бинарника сверить полные notices с конкретно разрешённым runtime classpath и фактическим составом APK.
- SDK/AGP/Gradle/JDK — инструменты сборки, не vendored частью проекта; запрашиваются через официальные каналы. Их SDK/расширения не прикладываются к исходному дереву.

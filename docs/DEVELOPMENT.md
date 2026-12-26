# Разработка KINQ NOIR Mobile

Android 12+ (API 31), target SDK 34, compile SDK 36. Используйте Linux/WSL, JDK 17 или 21, Android SDK 36, NDK 27.0.12077973 и CMake 3.22.1. Исходники нативных зависимостей включены в проект.

```sh
./gradlew :app:assembleRelease :app:testReleaseUnitTest :app:lintRelease
```

Сборка APK прошла; девять unit-тестов успешны, lint без ошибок; локальные проверки нативных компонентов успешны. Подписанный RC имеет четыре ABI. Запуск, меню и завершение теста стратегий подтверждены на физическом телефоне. Полная проверка маршрутизации, выключения/восстановления сети и управления с пульта Android TV остаётся в плане тестирования. Оригинальный ключ подписи не входит в исходники. Используйте собственный ключ для своих сборок.

[Атрибуция](../BUILD-AND-ATTRIBUTION.txt) · [Лицензия GPL-3.0](../LICENSE) · [Исходные коммиты](../UPSTREAM-COMMITS.txt).

## Проверки Telegram (1.1.0 RC)

Поиск запускается пользователем. JSON и текст из каталога не выполняются как код; распознаются только действительные MTProxy deep links, исключаются приватные и зарезервированные адреса, проверка ограничена 24 уникальными адресами. Пять новых тестов покрывают разбор URI, параметры, сетевые ограничения, сортировку и MTProto-ответ с nonce; 40 независимых проверок шифрования заголовка и запроса на JVM, а также 24 round-trip проверки ссылок из живого каталога прошли. Три пробных подключения с облачной машины не получили ответа; фактическое соединение с Telegram на Android пользователем ещё не проверено. Fake TLS отмечается как TCP-доступность, не как доказанный ответ MTProto.

## Расширенный поиск (1.2.0 RC)

Пять HTTPS-источников, до 240 публичных прокси в одном поиске, последовательные поиски отслеживают SHA-256 идентичности уже проверенных вариантов. Локальная диагностика различает ошибки DNS, TCP и MTProto. Для EE/Fake TLS проверяется протокол HMAC и запрос req_pq с проверкой nonce; отдельные статусы не подменяют реальное подключение в Telegram. Список сайтов и стратегий расширен: 116 команд, 16 встроенных закреплённых профилей, HTTPS-коды ошибок не считаются успехом, старые пользовательские настройки сохранены. HTTPS-тест доступности не подтверждает воспроизведение YouTube или голос Discord/UDP. 21 unit-тест прошёл, lint 0 ошибок, сборка подписана прежним ключом. Разобраны 1 213 уникальных ссылок из пяти живых списков; две выборки по 240 не повторялись. Облачные тестовые подключения завершились TCP-ошибкой. Нужен тест на телефоне с Wi-Fi и 4G.

## Release 1.3.1: in-app update check

The main screen and overflow menu open a cancellable GitHub update check. It uses the small first-party HTTPS static catalog [updates/stable-releases.json](../updates/stable-releases.json), with legacy GitHub API fallback only before catalog deployment (404), numeric version ordering (stable releases only; RC parsing is retained for test fixtures and not enabled by the app), the exact release APK and `SHA256SUMS` / `SHA256SUMS.txt` asset, and cross-checks the hash against GitHub's API digest when present. HTTPS redirects are restricted to official GitHub release asset hosts. The downloaded file is stored only in a dedicated app-private cache, verified by SHA-256, package identity, version name/code and the installed application's signing certificate set. The OS package installer requires user confirmation; if the device requires permission to install from this source, Android settings open and the user may decline. No background downloads or silent installation. The public release process must include a checksum manifest with the exact APK basename, preserve the new permanent signing key from 1.3.1 onward, and follow the [stable catalog publication procedure](../updates/README.md).

Instrumentation smoke tests in `NoirUpdateEntryPointTest` exercise the visible update button in phone and TV modes, including D-pad activation. They require a device/emulator; unit tests exercise release selection, invalid/missing manifest metadata, size bounds, digest match, URL restrictions, and package/signature/version checks.

### Signing transition and physical validation (1.3.1)

The previous release signing key is unavailable. The new permanent production certificate SHA-256 is
1fd2d60e12fb8a012483320d1e74e73dd096ed5e5ad6d0685ca68f68d0a39e17.
The APK has the same package name but Android correctly refuses to update an older installation signed
by a different key. A one-time settings export, verified backup, uninstall/reinstall and optional import
are required; never erase user data automatically. There is no signing-key or password in source,
CI artifacts or release assets. All 843 APK payload entries are unchanged from CI run 51927809435
(unsigned artifact SHA-256 31059a1af8fec47bc2b64b55c9f428d0d2838cc6585ee448482d546d5ae84bc1).
The signed APK SHA-256 is 9ce1e94ba76db6091b1aebb9eb91488cd7e172fc0c4483586d2cbfe27fd5fe17.

Physical phone: user confirmed production 1.3.1 installation and visible Check updates. A separate QA
package/signer/HTTPS catalog confirmed a real 1.3.1→1.3.2 download, verification and Android installer
flow (run 51936592918). This is not a production 1.3.1→1.3.2 update nor repeat physical TV validation.
The historical exact-draft upgrade from 1.2 cannot use the new signer; do not broaden runner permissions
or suppress Android signature checks. A future production upgrade QA baseline must be 1.3.1 signed
by the new permanent certificate; existing disposable emulator re-sign tests remain isolated code QA.


## Release 1.3.2: profile library, matching Android and TV release

- Source commit of APK: b181a90e5f0bc2ede5369d77a67cb42cf3af5976; build and emulator run [51997697772](https://github.com/HellReiser-GIF/KINQ-NOIR-Mobile/actions/runs/51997697772).
- Manual picker exposes 101 concrete commands (previously 16). Upgrade migration appends only the new library entries, preserving existing user profile text, order, labels and pins. Quick selection interleaves command families and uses 36 candidates; full selection includes the default and expands 116 bundled commands for 117 distinct candidates. YouTube and Discord may be checked separately or together.
- The recommended command is shown only when all selected HTTPS probes succeeded for a comparable completed result set. A user must confirm Apply; no silent change of connection.
- 33 Gradle unit tests passed (0 failures or errors), release minification and lint passed; independent actual Kotlin/JUnit tests passed 14/14 and Linux-host bundled native engine startup plus local SOCKS5 handshake passed 117/117. The latter is not a real ISP or Android connectivity test.
- All four full emulator jobs passed (phone API31/API35 x64, TV API31 x86/API36 x64). Each verified presentation and theme persistence across process restarts and 1.3.1→1.3.2 installation with a common disposable QA signer, profile editor/picker, domain list/cancel, strategy scope, Telegram UI, diagnostics, actual Check Updates against the then-current 1.3.1 public catalog, VPN consent and service transitions. Both TV runs used D-pad only.
- Each emulator sustained VPN operation for 909 seconds with 2 restart cycles and 21/21 successful local HTTP probes; total 84/84. 142 screenshots had no automated clickable-bounds issues. There were 138 pass checks, 4 explicit warnings that no live provider strategy test was performed, 0 failures and no app crashes/ANR.
- The production APK is signed with the same permanent certificate as 1.3.1. Its package is com.kinq.noir.mobile, versionName 1.3.2, versionCode 132, minSDK 31, targetSDK 34, universal four ABIs. APK Signature Scheme v2/v3 and 16 KiB alignment verified, and 829 regular non-signature ZIP entries have identical content to the reviewed unsigned CI APK. Unsigned SHA-256: d7cb0951ad88abba4029411364e89d7a18b544006a1298a535f76e30c6077d94. Signed SHA-256: c37519b2ec599fa86b928487043367adc1c7e2a446a23a9522779679129e3ce3.
- The exact production-signed upgrade/install on a physical Android or TV device was not tested. No live YouTube playback, Discord voice/UDP or real Russian carrier connectivity was established. Do not equate emulator local HTTP, scope UI checks or native parser startup with real provider reachability. Preserve the 1.3.1 signing transition and never weaken signature verification.
# Env Switcher — менеджер изолированных Android-окружений для Redmi Note 11 Pro 5G (veux)

MVP-приложение + архитектура для запуска изолированных окружений на Snapdragon 695 (SM6375,
kernel 5.4, Android 13 / MIUI-HyperOS, **без root**, **без KVM**).

Всё, что ниже, проверено на реальных ограничениях платформы. Готовых прошивок «Pixel 17» и
«One UI 9» не существует как GSI-образов, и ниже объяснено, почему их нельзя просто скачать.

---

## 1. Архитектура: что вообще возможно на этом железе

### 1.1. Что закрыто физически

| Вариант | Почему невозможен на veux |
|---|---|
| KVM / QEMU с ускорением (Waydroid-QEMU, Cuttlefish, VMOS «VM-режим») | `/dev/kvm` нет: стоковое ядро SM6375 5.4 без `CONFIG_KVM`. Гость не получит аппаратную виртуализацию ни при каких настройках приложения. |
| AVF / pKVM (`android.system.virtualmachine`) | Требует pKVM в ядре 5.15+/6.1+ и поддержки SoC. На 5.4 API просто отсутствует. |
| Свой kernel или kernel-модуль для гостя | `insmod` требует root, а GKI-модули Qualcomm подписаны; гость обязан жить на **хост-ядре**. |
| Полноценный Android-гость **без root** | Ядро даёт один binder-драйвер. Гостю нужен **свой экземпляр binderfs** (`mount -t binder`), свои mount/pid/ipc namespaces — всё это `CAP_SYS_ADMIN`. Без root — невозможно принципиально, а не «сложно». |

Отсюда следует единственная работающая декомпозиция — **два режима изоляции на одном ядре**:

```
                         ┌───────────────────────────────┐
                         │  Env Switcher (это приложение)│
                         │  профили · preflight · супервизор │
                         └───────────────┬───────────────┘
                 ┌───────────────────────┴────────────────────────┐
        PROOT_ROOTLESS (работает сейчас)              LXC_ROOT (нужен root)
        ─────────────────────────────────             ─────────────────────
        ptrace-трансляция путей, fake-UID             chroot + mount/pid/ipc ns
        без mount(), без namespaces                   per-container binderfs
        гость: Linux arm64 (glibc/musl)               гость: Android 13 GSI (bionic)
        GPU: недоступен (см. §5 ARCHITECTURE)         GPU: host /vendor + Adreno 619
        изоляция: UID приложения/SELinux untrusted_app изоляция: отдельный домен (sepolicy)
```

### 1.2. Выбранная архитектура

**Менеджер — это лаунчер профилей поверх двух взаимозаменяемых runtime'ов, а не «эмулятор».**

1. **`PROOT_ROOTLESS`** — единственный режим, который реально запускается на стоковом veux.
   Гость — Linux-arm64 rootfs (Alpine/Ubuntu), живёт в приватной папке приложения, работает под
   UID приложения. Никакого Android-фреймворка внутри — и это честно сказано в preflight.
2. **`LXC_ROOT`** — единственный режим, в котором может работать **Android-гость (AOSP GSI 13)**:
   `chroot` + namespaces + отдельный binderfs + `bind` хостового `/vendor` (read-only) + Adreno 619
   через host EGL/gralloc4. Требует root; скрипт `guest-init.sh` делает всю привилегированную работу,
   приложение само привилегированных syscall'ов не выполняет.

Ключевое инженерное решение: **приложение не пытается «быть контейнером»**. Оно (а) проверяет
совместимость до запуска, (б) поднимает процесс через `su -c` или proot, (в) супервизит его и
гарантированно снимает монтирования. Поэтому одна и та же UI-логика обслуживает оба режима, а
небезопасная часть сосредоточена в одном shell-скрипте, который можно прочитать целиком.

### 1.3. Почему «Pixel-стиль» и «One UI-стиль» — это не «скачать образ»

Treble GSI — это **только `system`-раздел**, который монтируется поверх *уже существующего*
Treble-совместимого `vendor`. В контейнере гость не приносит свой `vendor`: он делает
`bind` хостового `/vendor` (SM6375, Android 13). Значит:

- гость обязан быть **SDK 33**: его `libui`/`libgralloc`/`mapper` должны говорить с AIDL
  `android.hardware.graphics.allocator` и `mapper@4`, которые есть только в Android 13;
- Android 12 GSI (mapper@3/HIDL) и Android 14+ (mapper@5, другой VNDK/ABI) к этому `/vendor` не
  привяжутся — preflight блокирует их с конкретной причиной, а не молча падает в `gralloc` позже;
- **One UI / HyperOS / Pixel factory images не являются GSI**: они собраны вместе со своим vendor
  и своими HAL, не распространяются как system-образы и не могут быть привязаны к Qualcomm vendor.
  «Pixel-стиль» достижим только как **скин/лаунчер внутри Android 13 GSI**, а не как чужой Android.

Итог: реалистичный максимум на veux — **AOSP 13 GSI + произвольная оболочка (launcher/theme)** внутри.

---

## 2. Разделение ответственности: приложение vs подготовка образов

| Делает приложение | НЕ делает приложение (готовится снаружи) |
|---|---|
| CRUD профилей (JSON в песочнице) | Скачивание и распаковка GSI (`scripts/prepare-gsi.sh`) |
| `HostFacts.probe()` — факты о хосте (KVM, binderfs, SELinux, root, RAM, ABI) | Сборка/сбор arm64 `proot` (IMAGE-PREP §2) |
| `ImageInspector` — preflight-правила совместимости (blocker/warn) | Подготовка Linux rootfs (Alpine/Ubuntu) |
| Стейджинг `guest-init.sh` из assets | Magisk-модуль с sepolicy для домена контейнера |
| Запуск через `su -c` / proot, foreground-сервис | Нативный мост `libguestbridge.so` (gralloc/dmabuf → Surface) |
| Стриминг консоли гостя, ring-буфер, лог-файл | Настройка autostart/battery на MIUI (делает пользователь) |
| Остановка: kill + `umount` обратным порядком | |
| Перехват «назад»/жеста → возврат в менеджер | |

Приложение **не качает образы и не содержит бинарников**: proot-бинарник отсутствует в APK
намеренно — при его отсутствии runtime выдаёт явную ошибку со ссылкой на инструкцию сборки, а не
делает вид, что запустился.

---

## 3. MVP: что написано и как проверить

### 3.1. Структура

```
app/src/main/java/dev/veux/envswitcher/
├── MainActivity.kt                 # навигация LIST / EDIT / SESSION, запрос POST_NOTIFICATIONS
├── ManagerViewModel.kt             # состояние профилей + preflight + запуск/останов
├── data/EnvironmentProfile.kt      # модель: rootfs, runtime, renderer, displayBridge, w/h/dpi, binds
├── data/ProfileRepository.kt       # JSON-хранилище + дефолтные профили
├── core/HostFacts.kt               # probe: KVM, binderfs, binder, SELinux, su, RAM, ABI, MIUI
├── core/ImageInspector.kt          # правила совместимости → OK / WARN / BLOCKER
├── core/RootShell.kt               # su -c с таймаутом и честным exit-кодом
├── core/Paths.kt                   # ${FILES}, стейджинг скриптов, shell-quoting
├── core/RootfsProvisioner.kt       # распаковка встроенного Alpine rootfs (без сети и adb)
├── runtime/EnvironmentRuntime.kt   # интерфейс runtime + RuntimeHandle
├── runtime/ProotRuntime.kt         # PROOT_ROOTLESS
├── runtime/LxcRuntime.kt           # LXC_ROOT (через guest-init.sh)
├── service/EnvironmentService.kt   # foreground-сервис, супервизор одного гостя
├── service/SessionBus.kt           # StateFlow состояния + лог (без binder'а)
└── ui/…                            # ProfileListScreen, ProfileEditScreen, SessionScreen, GuestSurface
app/src/main/assets/scripts/guest-init.sh   # start/stop, монтирования, trap, umount
scripts/probe-host.sh                        # adb-диагностика хоста
scripts/prepare-gsi.sh                        # распаковка GSI и push на устройство
docs/ARCHITECTURE.md  docs/IMAGE-PREP.md  docs/TESTING.md  docs/RISKS.md
```

### 3.2. Сборка

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk        # platforms;android-34, build-tools;34.0.0
./gradlew assembleDebug                          # или: gradle assembleDebug
./gradlew testDebugUnitTest                      # 15 JVM-тестов: пути, preflight-правила, целостность бандла
# APK: app/build/outputs/apk/debug/app-debug.apk
```

Проверено в этом репозитории: `assembleDebug` собирается (AGP 8.5.2, Kotlin 1.9.24, Compose BOM
2024.06.00), APK ≈ 8.8 МБ, `assets/scripts/guest-init.sh` внутри, `minSdk 26 / targetSdk 34`.

### 3.3. Установка и первый запуск

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n dev.veux.envswitcher/.MainActivity

# что приложение увидело на хосте:
adb shell run-as dev.veux.envswitcher cat files/profiles.json
adb logcat -s EnvSwitcher:V
```

Шаг 0 — **снять факты о хосте** (до всего остального, это же входные данные для preflight):

```bash
chmod +x scripts/probe-host.sh
./scripts/probe-host.sh | tee probe-veux.txt
```

Ожидаемое на veux/HyperOS: `no /dev/kvm`, `binderfs` есть/нет, `getenforce → Enforcing`,
`su` отсутствует, `ro.board.platform → sm6375`, `MemTotal ≈ 7.5 GB`, AIDL-сервисы
`allocator`/`mapper` в `service list`.

### 3.4. Проверка preflight (без root, 2 минуты)

1. «New» → имя `bogus`, rootfs `/data/local/tmp/nope`, family `ANDROID_GSI`, runtime `PROOT_ROOTLESS`.
2. В карточке профиля появится blocker `runtime.proot_android` («Android guest cannot run under proot»),
   кнопка **Launch неактивна**.
3. Переключить family на `LINUX_ROOTFS` — blocker сменится на `rootfs.missing`; как только появится
   реальный каталог, профиль станет launchable.

Это и есть «честный» контракт: приложение отказывается стартовать заведомо нерабочую комбинацию
и объясняет, какое именно ABI-условие нарушено.

### 3.5. Встроенное окружение (v0.2.0) — работает сразу после установки

Начиная с 0.2.0 готовое окружение **лежит внутри APK**: ничего скачивать, распаковывать и
заливать через adb не нужно.

| Компонент | Что это | Размер |
|---|---|---|
| `assets/rootfs/alpine-minirootfs.bin` | Alpine 3.20.9 arm64 minirootfs (gzip) | 3.9 МБ |
| `jniLibs/arm64-v8a/libproot.so` | proot 5.1.107.102 (Termux build, `PT_INTERP=/system/bin/linker64`) | 260 КБ |
| `libproot_loader.so` | tracee-side loader proot'а (стат. ELF), путь в `PROOT_LOADER` | 18 КБ |
| `libtalloc.so`, `libandroid-shmem.so` | DT_NEEDED для proot (`libtalloc.so.2` создаётся в `files/libexec` при старте) | 48 КБ |

`RootfsProvisioner` при первом запуске приложения распаковывает rootfs в `${FILES}/envs/alpine`
через `/system/bin/tar`, проверяет `bin/busybox`, пишет маркер `.envswitcher-provisioned` и
пересчитывает preflight. Профиль «Alpine 3.20 (встроенный, без root)» после этого Launchable.

Проверка:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk   # или скачать APK из release
adb shell run-as dev.veux.envswitcher ls files/envs/alpine/bin/busybox
adb shell run-as dev.veux.envswitcher cat files/envs/alpine/.envswitcher-provisioned
# → source=alpine-minirootfs-3.20.9-aarch64.tar.gz / container=gzip
```

Два ограничения платформы, из-за которых бандл устроен именно так (проверено сборкой):

1. **AGP пакует только `*.so`** — файл `libtalloc.so.2` из APK молча исчезает, поэтому он едет как
   `libtalloc.so`, а нужное SONAME-имя создаётся копией в `files/libexec`;
2. **aapt2 разжимает `*.tar.gz`-ассеты** и убирает `.gz` (получался 9.1 МБ tar) — поэтому rootfs
   хранится как `.bin`, а контейнер определяется по magic `1f 8b` во время распаковки.

Запуск (0.3.0): у встроенного профиля `command` пустой, поэтому proot стартует `/bin/sh -i` и
сессия **живёт**, пока её не остановят. Внизу экрана сессии — поле ввода: команда уходит в stdin
гостя, вывод идёт в консоль. Проверка:

```text
$ cat /etc/os-release      → NAME="Alpine Linux", VERSION_ID=3.20.9
$ id                       → uid=0(root) … (fake-root proot -0)
$ uname -m                 → aarch64
$ ls /                     → dev etc home lib media mnt opt proc root run sbin srv sys tmp usr var
```

Статус в шапке остаётся `RUNNING`; выход — «назад»/кнопка/уведомление → возврат в менеджер,
профиль снова Launchable. Если задать в профиле `command`, он выполнится один раз и сессия
завершится с кодом выхода (так работает AOSP-профиль).

Что означает «без root здесь нет GPU»: proot-гость — это musl-arm64, а `libEGL_adreno.so`
собран под bionic, поэтому `HOST_GLES` для `LINUX_ROOTFS` блокируется preflight'ом (см. §5).
Встроенный профиль использует `SWIFTSHADER`.

### 3.5-бис (legacy). Ручная заливка rootfs через adb

Остаётся как альтернатива и как единственный путь для своего дистрибутива:

```bash
# 1) Alpine arm64 minirootfs
curl -LO https://dl-cdn.alpinelinux.org/alpine/v3.20/releases/aarch64/alpine-minirootfs-3.20.3-aarch64.tar.gz
mkdir -p rootfs && tar xzf alpine-minirootfs-3.20.3-aarch64.tar.gz -C rootfs

# 2) статический proot arm64 → в APK: app/src/main/assets/proot/proot-arm64
#    (сборка: docs/IMAGE-PREP.md §2), затем пересобрать APK

# 3) залить rootfs в приватную папку приложения (debug-сборка, run-as разрешён)
adb shell run-as dev.veux.envswitcher mkdir -p files/envs/alpine
(cd rootfs && tar -cf - .) | adb shell "run-as dev.veux.envswitcher tar -C files/envs/alpine -xf -"
adb shell run-as dev.veux.envswitcher ls files/envs/alpine/etc/os-release
```

В приложении: профиль `rootfs = ${FILES}/envs/alpine`, `LINUX_ROOTFS`, `PROOT_ROOTLESS`,
`renderer = SWIFTSHADER`, команда `id; uname -a; cat /etc/os-release` → **Launch**.

Ожидаемо: экран сессии, в консоли `[proot] …`, затем вывод `uid=0(root)` (fake-root proot),
`Linux … aarch64`, строка `Alpine Linux v3.20`, статус `EXITED · exit 0`. Кнопка/жест «назад» →
останов и возврат в менеджер.

Лог сессии на устройстве:

```bash
adb shell run-as dev.veux.envswitcher ls files/logs
adb shell run-as dev.veux.envswitcher cat files/logs/<profileId>.log
```

### 3.5-тер. Что было сломано в 0.2.0 и как это закрыто тестами

В 0.2.0 профили в UI показывали `${FILES}/envs/alpine`, и blocker был тот же: preflight вызывал
`File(profile.rootfsPath)` **до** подстановки плейсхолдера, поэтому даже успешно распакованный
rootfs выглядел отсутствующим и Launch оставалась недоступной. Разрешение путей жило только
внутри сервиса, т.е. проверялось не то, что запускается.

Исправлено архитектурно, а не заплаткой:

- `ImageInspector.inspect(profile, host, resolvePath)` — резолвер обязателен, забыть его нельзя
  (компилятор не даст);
- `Paths.expand()` вынесен в чистую функцию и покрыт тестами;
- в UI добавлен баннер состояния встроенного rootfs с текстом ошибки и кнопкой «Повторить
  распаковку» — раньше сбой распаковки был виден только через adb;
- регрессионный тест `raw placeholder without resolution is blocked` фиксирует именно эту ошибку.

```bash
./gradlew testDebugUnitTest
# PathsTest 4, ImageInspectorTest 7, BundleFormatTest 4 — 15/15 passed
```

### 3.6. Проверка Android-гостя (нужен root)

```bash
./scripts/prepare-gsi.sh ~/Downloads/system.img gsi-aosp13   # распаковка + push
adb shell su -c 'ls -l /data/local/tmp/envswitcher/gsi-aosp13/system/build.prop'
```

Профиль: `ANDROID_GSI` + `LXC_ROOT`. Что должно произойти на MVP-уровне:

- `guest-init.sh` монтирует `tmpfs`, `proc`, `sysfs`, `binderfs`, `bind`-ит `/dev/kgsl-3d0`,
  `/vendor` (ro), пишет `mounts.list`;
- в консоли видны строки `mounted …` и запуск `servicemanager`;
- **фреймворк гостя на MVP не поднимается** — это следующий этап (§5.3 ARCHITECTURE), и в
  документации это заявлено прямо, а не замаскировано;
- останов → `umount` обратным порядком, `/data` и `/vendor` хоста не изменяются.

Проверка чистоты после останова (обязательно на каждом прогоне):

```bash
adb shell su -c "mount | grep -c envswitcher"      # ожидается 0
adb shell su -c "ps -A | grep -E 'servicemanager|surfaceflinger' | grep -v system"
```

### 3.7. Перехват выхода

Реализовано тремя независимыми путями, все ведут в `SessionBus → EnvironmentService.ACTION_STOP`:

1. `BackHandler` в `SessionScreen` (жест «назад» и системная кнопка);
2. кнопка в тулбаре «← Manager»;
3. явная кнопка «Stop environment and return to manager»;
4. плюс action **Stop environment** в уведомлении foreground-сервиса (работает, когда приложение
   свёрнуто, — на MIUI это единственный надёжный путь).

`ACTION_STOP` → SIGTERM процессу-обёртке → `guest-init.sh stop` (trap + идемпотентный `umount -l`)
→ `stopSelf()`. `onDestroy()` сервиса тоже вызывает `stopSession()`, поэтому «убийство» сервиса
системой не оставляет висящих монтирований.

---

## 4. Критические риски на MIUI/HyperOS и как тестировать безопасно

Подробно — `docs/RISKS.md`; кратко:

| Риск | Механика | Что делает прототип |
|---|---|---|
| SELinux enforcing | контейнер наследует домен вызывающего; `mount -t binder` из `untrusted_app` запрещён neverallow; `magiskpolicy`-патч нужен отдельным модулем | скрипт **не** делает `setenforce 0`; при отказе — сообщает и завершается с кодом 90 |
| MIUI «Battery saver» / autostart | убивает фоновые сервисы и замораживает процесс | foreground-service типа `specialUse` + action Stop в уведомлении; в инструкции — autostart + `deviceidle whitelist` |
| 8 GB RAM / LMKD | MIUI занимает 3.5–4.5 ГБ; гость + tmpfs `upper` overlay съедают ещё 1–2 ГБ → LMKD убивает SystemUI | лимиты `tmpfs` (64/256/1024 МБ) в скрипте, ring-буфер лога 600 строк, никаких дампов кадра в память |
| SurfaceFlinger/AudioFlinger | гость не должен запускать хостовые `surfaceflinger`/`audioserver`; AudioFlinger — эксклюзивный HAL | `guest-init.sh` поднимает только гостевые бинарники из `$ROOT`; аудио в MVP отсутствует |
| Повреждение `/data` | `bind`/`overlay` поверх хостовых путей, забытые монтирования | `guard_target()` отказывает любому пути вне rootfs; отказ на `/`, `/data`, `/system`, `/vendor`; `mounts.list` + обратный `umount` в trap и в stop |
| Bootloop после Magisk-модуля | кривой sepolicy-модуль | прототип не устанавливает модулей автоматически; в инструкции — обязательный бэкап stock `boot.img` и порядок восстановления |

Безопасный порядок тестирования (детально — `docs/TESTING.md`):

```bash
# 0. бэкап и точка возврата
adb pull /dev/block/bootdevice/by-name/boot stock-boot.img   # требует root
# 1. только диагностика, ничего не меняет
./scripts/probe-host.sh
# 2. только rootless-профиль (нулевой риск для системы)
adb install -r app/build/outputs/apk/debug/app-debug.apk
# 3. root-режим — только после 1-2, и только с проверкой "mount | grep" после каждого прогона
# 4. откат: fastboot flash boot stock-boot.img
```

---

## 5. Что в MVP не сделано (осознанно и явно)

1. **Нативный мост дисплея** (`libguestbridge.so`): гость должен рисовать в собственный
   виртуальный дисплей и отдавать `dmabuf` в `SurfaceView` менеджера. В MVP есть `SurfaceView`-
   приёмник и лог его геометрии (`GuestSurface`), но передача буферов не реализована — поэтому
   `DisplayBridge = LOG_ONLY` по умолчанию, и UI это подписывает.
2. **Boot Android-фреймворка гостя** (property service, `hwservicemanager`, zygote, `system_server`):
   MVP доходит до монтирований и запуска `servicemanager`. Это самый большой оставшийся кусок.
3. **Ввод** (touch/key injection в гостя) — не реализован, экран сессии принимает только выход.
4. **Аудио** — отсутствует: конфликт с AudioFlinger хоста решается только проксированием HAL.
5. `proot` теперь **входит** в APK (как native libs, см. §3.5), но Android-гость по-прежнему
   требует root: встроен только rootless-путь. Лицензии и источники — `THIRD-PARTY-NOTICES.md`.

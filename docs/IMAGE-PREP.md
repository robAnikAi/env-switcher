# IMAGE-PREP — подготовка образов вне приложения

**С версии 0.2.0 этот документ нужен только для своего образа.** Готовое rootless-окружение
(Alpine 3.20.9 + proot + libtalloc + libandroid-shmem) уже лежит внутри APK: `RootfsProvisioner`
распаковывает его при первом запуске, adb и интернет не требуются. Пересобрать бандл из
первоисточников: `bash scripts/fetch-bundle.sh` (проверяет SHA-256, см. `THIRD-PARTY-NOTICES.md`).

Ниже — ручной путь: свой дистрибутив в rootless-режиме и Android-гость под root.

Приложение не качает и не собирает образы. Всё ниже выполняется на PC/Termux и попадает на
устройство готовым каталогом. Ни одна команда здесь не скачивает «прошивку Pixel/One UI»: таких
GSI не существует (см. `ARCHITECTURE.md §3.2`).

Требования к свободному месту: GSI `system.img` ≈ 1.6–2.2 ГБ, распакованный каталог ≈ 2.5–3 ГБ,
плюс overlay. На veux (128/256 ГБ) это не проблема, но `guest-images/` в git не коммитится.

## 1. Android-гость: AOSP 13 GSI (SDK 33, arm64)

Источник — официальные Treble-сборки AOSP (`system.img` в архиве `aosp_arm64-img-*.zip` из
ci.android.com) либо публичные Treble-сборки сообщества. **Проверять SDK обязательно**: подходит
только SDK 33 (см. таблицу совместимости).

```bash
# 0) распаковать архив сборки
unzip aosp_arm64-img-*.zip -d gsi/

# 1) определить формат: GSI 12+ — erofs, старые — sparse ext4
file gsi/system.img

# 2) sparse ext4 → raw (если нужно)
simg2img gsi/system.img gsi/system.raw.img

# 3) извлечь дерево (erofs)
sudo apt install erofs-utils        # даёт fsck.erofs
fsck.erofs --extract=gsi/rootfs/system gsi/system.img

#    либо ext4:
debugfs -R "rdump / gsi/rootfs/system" gsi/system.raw.img

# 4) проверить ДО отправки на устройство
grep -E '^ro\.(build\.version\.sdk|build\.version\.release|treble\.enabled|product\.cpu\.abilist)=' \
     gsi/rootfs/system/build.prop
# ожидается: sdk=33, treble.enabled=true, abilist содержит arm64-v8a
```

Или одной командой (проверяет и пушит):

```bash
./scripts/prepare-gsi.sh gsi/system.img gsi-aosp13
# → /data/local/tmp/envswitcher/gsi-aosp13/system/{build.prop,bin,lib64,...}
```

Почему в `/data/local/tmp`: гостю нужны **exec-права** на `system/bin/*`. `/sdcard` (FUSE)
их не даёт, а приватная папка приложения недоступна для `adb push` без `run-as`. `/data/local/tmp`
— стандартная точка обмена, `/data` смонтирован с exec.

Проверка, что образ действительно готов:

```bash
adb shell 'ls -l /data/local/tmp/envswitcher/gsi-aosp13/system/bin/servicemanager \
                  /data/local/tmp/envswitcher/gsi-aosp13/system/lib64/libEGL.so'
adb shell 'head -c 200 /data/local/tmp/envswitcher/gsi-aosp13/system/build.prop'
```

## 2. Rootless-путь: static proot для arm64

Нужен **статически слинкованный** `proot` (bionic). Самый короткий честный путь — взять его из
Termux, где он уже собран под Android/arm64:

```bash
# на устройстве, в Termux:
pkg install proot
file  "$(command -v proot)"        # должно быть: ELF 64-bit LSB executable, ARM aarch64, statically linked
cp "$(command -v proot)" /sdcard/Download/proot-arm64

# на PC:
adb pull /sdcard/Download/proot-arm64 app/src/main/assets/proot/proot-arm64
ls -l app/src/main/assets/proot/proot-arm64     # ~1.5-2 МБ
```

Сборка из исходников (если нужен свой бинарник) — `github.com/termux/proot`, требует `talloc`;
кросс-компиляция NDK статически:

```bash
git clone --depth=1 https://github.com/termux/proot.git && cd proot/src
# NDK r25+, target aarch64-linux-android24, -static, talloc собирается тем же тулчейном
```

Приложение **не** содержит бинарник в репозитории: после добавления файла нужно пересобрать APK
(`./gradlew assembleDebug`). Если файла нет — `ProotRuntime` выдаёт `RuntimeUnavailable` с
объяснением, а не «тихо не работает».

`packaging { jniLibs { useLegacyPackaging = true } }` в `app/build.gradle.kts` нужен, если
переместить бинарник в `jniLibs/arm64-v8a/libproot.so`: только `nativeLibraryDir` исполняем для
app-процессов на API 29+.

## 3. Linux rootfs (Alpine / Ubuntu), PROOT_ROOTLESS

```bash
# Alpine (≈3 МБ, быстрее всего для проверки MPV-цикла запуска)
curl -LO https://dl-cdn.alpinelinux.org/alpine/v3.20/releases/aarch64/alpine-minirootfs-3.20.3-aarch64.tar.gz
mkdir -p rootfs && tar xzf alpine-minirootfs-3.20.3-aarch64.tar.gz -C rootfs

# Ubuntu base (≈30 МБ)
curl -LO https://partner-images.canonical.com/core/jammy/current/ubuntu-jammy-core-cloudimg-arm64-root.tar.gz
mkdir -p rootfs-ubuntu && tar xzf ubuntu-jammy-core-cloudimg-arm64-root.tar.gz -C rootfs-ubuntu
```

Заливка в приватную папку приложения (debug-сборка, `run-as` разрешён):

```bash
adb shell run-as dev.veux.envswitcher mkdir -p files/envs/alpine
(cd rootfs && tar -cf - .) | adb shell "run-as dev.veux.envswitcher tar -C files/envs/alpine -xf -"
adb shell run-as dev.veux.envswitcher ls files/envs/alpine/etc/os-release
```

Для release-сборки `run-as` недоступен: заливать в `/data/local/tmp/envs/...`, затем из приложения
(или через `cp` в shell с правами приложения) переносить в `${FILES}/envs/...`. Копирование из
`/data/local/tmp` работает, потому что `adb push` создаёт файлы `0644`, а каталоги `0755`.

## 4. Root: Magisk и SELinux

Разблокировка загрузчика на veux зависит от региона/аккаунта и политики HyperOS — это не то, что
можно предполагать. Если root есть:

- `su -c` в Magisk запускает процесс в домене `u:r:magisk:s0` — он может `mount`, поэтому
  `guest-init.sh` работает «из коробки»;
- но гость наследует **этот же** домен, то есть получает широкие права. Для изоляции нужен
  отдельный домен и модуль:

```bash
# черновик, требует ревью под конкретную прошивку:
magiskpolicy --live \
  "create envswitcher" \
  "attributize envswitcher" \
  "allow envswitcher self:process *" \
  "allow envswitcher gpu_device:chr_file rw_file_perms" \
  "allow envswitcher vendor_file:file r_file_perms" \
  "allow envswitcher system_file:file rx_file_perms" \
  "allow envswitcher tmpfs:dir create_dir_perms" \
  "allow envswitcher binder_device:chr_file rw_file_perms"
```

`--live` действует до перезагрузки; постоянный вариант — модуль с `sepolicy.rule`.
**Не** выключать SELinux (`setenforce 0`) для «чтобы заработало»: это снимает защиту всего хоста.

## 5. «Оболочки» (Pixel / One UI стиль)

Внутри Android 13 GSI это ставится как обычный APK — лаунчер и тему:

```bash
adb shell am start -n com.android.settings/.Settings   # внутри гостя — после boot фреймворка
```

Честная формулировка: гость — это AOSP 13; «One UI-стиль» = сторонний лаунчер/иконпак/тема, а не
код One UI. Иная ОС (настоящий One UI, HyperOS, свежий Pixel) требует своего vendor и своего ядра —
в контейнере на 5.4 это недостижимо.

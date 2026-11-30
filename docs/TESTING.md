# TESTING — пошаговая проверка с ожидаемым результатом

Порядок обязателен: каждый следующий этап повышает риск. Не переходить дальше, пока текущий не
дал ожидаемый вывод.

## Этап 0. Диагностика хоста (ничего не меняет)

```bash
./scripts/probe-host.sh | tee probe-veux.txt
```

Ожидаемо на veux / HyperOS 13:

| Проверка | Ожидание |
|---|---|
| `ls /dev/kvm` | `No such file or directory` |
| `uname -r` | `5.4.x…` |
| `getenforce` | `Enforcing` |
| `which su` | пусто (на стоковой прошивке) |
| `ro.board.platform` | `sm6375` |
| `service list \| grep allocator` | `android.hardware.graphics.allocator.IAllocator/default` |
| `MemTotal` | ≈ 7.5 ГБ |

Если `/dev/kvm` **есть** — устройство не то, что заявлено в задаче, и выводы §1 ARCHITECTURE надо
перепроверить.

## Этап 1. Сборка и установка

```bash
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n dev.veux.envswitcher/.MainActivity
```

Ожидаемо: экран «Environments», карточка **Host** с фактическими данными устройства, два
профиля из seed.

## Этап 2. Preflight-правила (проверка «отказа»)

1. New → `rootfs=/data/local/tmp/nope`, `ANDROID_GSI`, `PROOT_ROOTLESS` → Save.
2. В карточке: blocker `runtime.proot_android`, **Launch неактивна**.

Ожидаемый текст: «An Android guest cannot run under proot: the framework needs its own binderfs
mount…». Это главный тест логики: приложение не даёт запустить заведомо нерабочее.

3. Тот же профиль → `LINUX_ROOTFS` → blocker меняется на `rootfs.missing`.
4. Существующий seed-профиль AOSP: blocker `root.missing` (на стоковом устройстве).

## Этап 3. Rootless end-to-end (Linux rootfs)

Подготовка (см. `IMAGE-PREP.md §2–3`): `proot-arm64` в assets, Alpine rootfs в
`${FILES}/envs/alpine`, пересборка APK.

```bash
adb shell run-as dev.veux.envswitcher ls files/envs/alpine/etc
```

Запуск профиля `rootfs=${FILES}/envs/alpine`, `LINUX_ROOTFS` + `PROOT_ROOTLESS` +
`SWIFTSHADER`, команда `id; uname -a; cat /etc/os-release`.

Ожидаемо:

```
[proot] /data/user/0/dev.veux.envswitcher/files/bin/proot --link2symlink --kill-on-exit …
uid=0(root) gid=0(root) groups=0(root)
Linux localhost 5.4.… aarch64 Linux
NAME="Alpine Linux"
```

Статус `EXITED · exit 0`. Затем:

- жест/кнопка «назад» → `STOPPING` → возврат в список, профиль снова Launchable;
- `adb shell run-as dev.veux.envswitcher cat files/logs/<id>.log` содержит тот же вывод;
- уведомление исчезло после останова.

Негативный тест: `rootfs=${FILES}/envs/missing` → preflight blocker, сервис не стартует.
Второй негативный: удалить `assets/proot/proot-arm64` → сессия `FAILED` с сообщением
`Bundled proot binary is missing…` (а не пустой экран).

## Этап 4. Проверка перехвата выхода и очистки

```bash
# 1) запустить rootless-сессию, затем свернуть приложение и нажать Stop в уведомлении
adb shell dumpsys activity services dev.veux.envswitcher | grep -E "ServiceRecord|isForeground"
# 2) после останова сервиса быть не должно
# 3) проверить, что процесс гостя не остался
adb shell ps -A | grep -E "proot|envswitcher" 
```

Ожидаемо: после Stop в уведомлении — ни сервиса, ни proot-процесса.

Жест «назад» из экрана сессии — тот же результат (BackHandler → `ACTION_STOP`).
Принудительное убийство: `adb shell am force-stop dev.veux.envswitcher` → `onDestroy` сервиса
выполняет `stopSession()` (проверить на устройстве с root: `mount | grep envswitcher` = 0).

## Этап 5. Android-гость, root (только после 0–4)

```bash
./scripts/prepare-gsi.sh gsi/system.img gsi-aosp13
```

Профиль `ANDROID_GSI` + `LXC_ROOT`, `/data/local/tmp/envswitcher/gsi-aosp13`.

Ожидаемо в консоли сессии (MVP-уровень):

```
[lxc] su -c sh '/data/user/0/…/files/scripts/guest-init.sh' start '/data/local/tmp/…' 720 1280 280 …
guest-init: mounted tmpfs -> /data/local/tmp/envswitcher/gsi-aosp13/dev
guest-init: binderfs mounted (isolated service namespace)
guest-init: mounted /vendor -> …/vendor
guest-init: start /system/bin/servicemanager
```

Если `binderfs` не смонтировался — в логе будет `WARN: binderfs unavailable; binding host
/dev/binder (guest is NOT isolated)`. Это ожидаемое поведение на ядрах без `BINDER_CTL_ADD` в
пользовательском пространстве, и оно честно маркируется.

**Фреймворк гостя (zygote/system_server) на MVP не поднимается** — это заявленное ограничение, а не
баг: см. `ARCHITECTURE.md §3.3`, шаги 5–7.

Обязательная проверка чистоты:

```bash
adb shell su -c "mount | grep envswitcher"        # пусто
adb shell su -c "ps -A | grep -E 'servicemanager' | grep -v system"  # пусто
adb shell su -c "ls -a /data/local/tmp/envswitcher/gsi-aosp13 | grep envswitcher.session"  # пусто
```

## Этап 6. Откат

```bash
adb uninstall dev.veux.envswitcher
# root-режим: снять оставшиеся монтирования (stop идемпотентен, но проверяем руками)
adb shell su -c "for m in \$(mount | awk '/envswitcher/{print \$3}'); do umount -l \$m; done"
adb shell su -c "mount | grep -c envswitcher"   # 0
adb shell su -c "rm -rf /data/local/tmp/envswitcher"
# Magisk-модуль (если ставился): удалить в /data/adb/modules и перезагрузиться
```

## Что в этом наборе не проверяется автоматически

- Реальный boot Android-фреймворка гостя (не реализован в MVP).
- Аппаратный GLES в госте (нативный мост не реализован; `GuestSurface` только логирует геометрию).
- Аудио, ввод, многопользовательские сценарии.
- Поведение на прошивках, отличных от HyperOS 13 для veux.

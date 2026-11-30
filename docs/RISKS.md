# RISKS — MIUI/HyperOS, память, SELinux, монтирования

## 1. SELinux

- На стоковом veux `getenforce` → `Enforcing`. Домен приложения — `untrusted_app`.
- `mount -t binder`, `mount -t tmpfs`, `unshare(CLONE_NEWNS)` из `untrusted_app` запрещены
  (neverallow). Это не настраивается приложением и не обходится «правильным флагом».
- Следствие: `LXC_ROOT` без root не запускается **никогда**; `PROOT_ROOTLESS` не трогает mount
  вообще.
- В root-режиме гость наследует домен `u:r:magisk:s0` (если запущен через Magisk `su`). Работает,
  но это широкие права: гость видит больше, чем должен. Отдельный домен (`envswitcher`) —
  задача модуля sepolicy, а не приложения.
- **Запрещено** «решать» проблему через `setenforce 0`: это отключает защиту всего устройства,
  включая защиту от самого гостя.

Мониторинг отказов:

```bash
adb shell su -c "dmesg | grep -i avc | tail -20"
adb shell su -c "logcat -b events -d | grep avc | tail"
```

## 2. MIUI/HyperOS: убийство фоновых процессов

Поведение, которое ломает контейнер:

- «Battery saver»/«Autostart» блокируют старт сервисов и замораживают процесс при выключении экрана;
- периодическая «очистка» убивает процессы без учёта foreground-сервиса;
- LMKD агрессивнее стокового (MIUI правит `ro.lmk.*`).

Что сделано в прототипе: foreground-service типа `specialUse`, action **Stop environment** в
уведомлении, `SessionBus` живёт в процессе сервиса, а не Activity.

Что должен сделать пользователь (один раз):

```bash
adb shell dumpsys deviceidle whitelist +dev.veux.envswitcher
adb shell cmd appops set dev.veux.envswitcher RUN_IN_BACKGROUND allow
adb shell cmd appops set dev.veux.envswitcher RUN_ANY_IN_BACKGROUND allow
# вручную: Настройки → Приложения → Env Switcher → Автозапуск = вкл, Экономия заряда = без ограничений
```

## 3. Память (8 ГБ, из них MIUI занимает 3.5–4.5 ГБ)

Риски:

- гость + `tmpfs` (`/dev` 64 МБ, `/tmp` 256 МБ, `/data` до 1 ГБ) + overlay `upper` в RAM:
  в худшем случае 1.5–2 ГБ сверху → LMKD начинает убивать `SystemUI`;
- ring-буфер лога ограничен 600 строками, лог-файл пишется на диск (не в RAM), дампы кадра в MVP
  отсутствуют — это сделано специально.

Контроль:

```bash
adb shell dumpsys meminfo | head -25
adb shell cat /proc/pressure/memory 2>/dev/null
adb shell su -c "cat /sys/fs/cgroup/memory.max 2>/dev/null"   # root: лимит для гостя
```

Рекомендация для root-режима: завести cgroup v2 для дерева гостя и поставить
`memory.high` ≈ 2 ГБ, чтобы гость страдал первым, а не хост.

## 4. Конфликты SurfaceFlinger / AudioFlinger

- **SurfaceFlinger**: в системе может быть только один владелец дисплея. Гостевой SF обязан
  работать с виртуальным дисплеем и отдавать кадры менеджеру (см. `ARCHITECTURE.md §5`).
  Запуск гостевого бинарника с именем `surfaceflinger`, который попытается открыть HWC, приведёт к
  отказу и/или к конфликту за `/dev/dri` — скрипт поднимает только гостевые бинарники из `$ROOT`.
- **AudioFlinger**: HAL аудио — эксклюзивный. Гостевой `audioserver` не сможет открыть устройство;
  попытка «поделить» его напрямую ломает звук хоста. Поэтому в MVP аудио отсутствует; правильный
  путь — проксирование через `AudioPolicyService` хоста (RPC/`AudioTrack` в менеджере), вне MVP.
- **`bind`/`overlay` поверх `/vendor`**: только `ro`. Запись в `/vendor` хоста — прямой путь к
  неработающей камере/модему после перезагрузки.

## 5. Повреждение `/data`

Защита реализована в `guest-init.sh`:

1. `guard_target()` пропускает только пути вида `$ROOT/...`;
2. явный отказ на `/`, `/data`, `/system`, `/vendor`, `/dev`, `/proc`, `/sys`, `/storage*`;
3. каждый успешный mount пишется в `$SESSION_DIR/mounts.list`, снимается в обратном порядке
   (`tac` + `umount -l`);
4. `trap ... INT TERM EXIT`, плюс `stop` идемпотентен, плюс `onDestroy()` сервиса вызывает stop;
5. гостевой `/data` — `tmpfs`, а не хостовый раздел.

Проверка после каждого прогона:

```bash
adb shell su -c "mount | grep -c envswitcher"   # 0
adb shell su -c "ls -a /data/local/tmp/envswitcher/gsi-aosp13 | grep -c envswitcher.session"  # 0
```

## 6. Bootloop и откат

- Кривой sepolicy-модуль или Magisk-модуль → bootloop. Всегда иметь `stock boot.img`:

```bash
adb shell su -c "dd if=/dev/block/bootdevice/by-name/boot of=/sdcard/stock-boot.img"
adb pull /sdcard/stock-boot.img
# откат:
fastboot flash boot stock-boot.img && fastboot reboot
```

- Разблокировка загрузчика стирает данные — делать бэкап до неё.
- Тестировать root-режим только после того, как rootless-путь пройден полностью: так исключается
  половина переменных.

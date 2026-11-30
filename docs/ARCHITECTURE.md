# ARCHITECTURE

Документ фиксирует границы платформы: что именно ломается при попытке запустить «другой Android»
на veux, и какая схема из этого следует. Все утверждения — про конкретное железо
(SM6375, Adreno 619, kernel 5.4, Android 13, no root, no KVM), а не про Android «в общем».

## 1. Ось ограничений

```
свой kernel?  ──нет──►  гость живёт на хост-ядре 5.4
                          │
KVM?          ──нет──►  нет аппаратной виртуализации (AVF/pKVM тоже нет: нужен 5.15+)
                          │
root?         ──нет──►  нет mount(), нет namespaces, нет binderfs
                          │
                          ├─► остаётся user-space: proot (Linux userland) или hooking-контейнер APK
                          └─► Android-гость = только same-kernel container ⇒ нужен root
```

Три вывода, которые определяют весь дизайн:

1. **Один kernel на всех.** Гость не может принести свой binder-драйвер, свои модули, свой
   `ashmem`. Всё, что делает ядро, — версия 5.4 от Qualcomm.
2. **Один vendor на всех.** `/vendor` (gralloc4/mapper4, EGL Adreno, audio/vibrator HAL) —
   хостовый. Гость обязан говорить на его ABI.
3. **Один SurfaceFlinger на всех.** Дисплеем владеет хостовый `system_server`; контейнер не может
   открыть HWC и не может «стать» экраном.

## 2. Runtime A: `PROOT_ROOTLESS`

```
app (untrusted_app, uid=10xxx)
 └─ proot --link2symlink -0 -r <rootfs> -b /dev -b /proc -b /sys
     └─ /bin/sh -lc "<command>"
         └─ гость видит fake-root, реально — UID приложения
```

- `PROOT_NO_SECCOMP=1` обязателен: Android ограничивает seccomp для app-процессов, а proot
  ускоряется через собственный seccomp-фильтр.
- `--link2symlink` нужен, потому что hardlink между разными ФС в песочнице недоступны.
- Абсолютные пути трансформируются в `rootfs/...` в user space: **никаких настоящих `mount`**.
- Что даёт: запуск произвольного Linux-arm64 userland, полный контроль над `rootfs`, ноль
  привилегий, ноль риска для `/data`.
- Чего не даёт: Android framework (нужен `mount -t binder`), аппаратный GL (см. §5), системные
  сервисы, HAL.

Безопасность: гость = тот же UID и тот же SELinux-домен, что приложение. Он читает песочницу
приложения и **не** получает доступа к чужим данным. Границу изоляции обеспечивает Android, а не
контейнер; это надо понимать при запуске недоверенного кода.

## 3. Runtime B: `LXC_ROOT` (единственный путь к Android-гостю)

### 3.1. Пространства и монтирования

```
$ROOT (каталог rootfs на /data/local/tmp/envswitcher/<name>)
├── system/            ← распакованный GSI (или loop-mount erofs system.img, ro)
├── .ovl/{upper,work}  ← overlay поверх system: гость не мутирует образ
├── vendor/            ← bind /vendor (ro)              ← EGL/gralloc/HAL хоста
├── dev/               ← tmpfs
│   ├── binderfs/      ← СВОЙ binderfs: изолированное пространство имён сервисов
│   ├── kgsl-3d0       ← bind: GPU Adreno 619
│   └── dma_heap, dri  ← bind: буферы
├── proc/ sys/        ← собственные экземпляры
├── data/             ← tmpfs (не хостовый /data!)
└── tmp/ run/
```

Почему per-container binderfs критичен: имена сервисов в binder глобальны для устройства. Без
своего binderfs гостевой `servicemanager` зарегистрирует `activity`/`package` в хостовом
пространстве и столкнётся с `system_server` — это не «мелкий баг», а мгновенная поломка хоста.
`guest-init.sh` монтирует `binderfs`; если узел `binder` не создан ядром (нужен `BINDER_CTL_ADD`
из userspace), скрипт **честно предупреждает** и откатывается на `bind /dev/binder`, помечая, что
изоляции в этом случае нет.

### 3.2. Почему guest = ровно Android 13

Гость использует хостовые `/vendor/lib64` и хостовые HAL-сервисы через binder. Значит:

| Компонент | Что требует гость | Что есть у хоста (Android 13) |
|---|---|---|
| gralloc | `mapper@4`, AIDL `allocator` | AIDL `android.hardware.graphics.allocator` + `mapper4` |
| libui | NDK-ABI VNDK 33 | VNDK 33 |
| binder | `libbinder` с поддержкой текущего протокола | binder 5.4 + binderfs |
| EGL | `libEGL_adreno.so` (bionic!) | bionic, Android 13 |

Отсюда матрица:

| Гость | Итог |
|---|---|
| **AOSP 13 GSI (SDK 33), arm64** | единственный совместимый вариант |
| Android 12 GSI (mapper@3, HIDL allocator) | не привяжется к AIDL-only vendor |
| Android 14/15 GSI | другой VNDK/ABI, mapper@5; плюс 16 KB pages в 15 |
| Android 9/10 (gralloc1/2) | нет ни HIDL-шимов, ни совместимого `libui` |
| Pixel factory image / One UI / HyperOS | не GSI: собственный vendor + подписанные образы; к Qualcomm vendor не привязываются |
| Любой не-arm64 | ABI-миссматч |

`ImageInspector` реализует ровно эту таблицу: SDK-сравнение с хостом, `ro.treble.enabled`,
`abilist`, наличие `libEGL.so`/`app_process64`/`servicemanager`.

### 3.3. Boot-последовательность гостя (цель, за пределами MVP)

```
1  mount tmpfs/proc/sys/dev/run, binderfs, /vendor (ro), /dev/kgsl-3d0
2  property service  (гостевые props; нельзя писать в хостовый property area)
3  vndservicemanager + hwservicemanager (гостевые, из $ROOT/system/bin)
4  servicemanager  (свой binderfs)
5  zygote64  → system_server  (гостевой, со своим PackageManager)
6  композитор: см. §5 — виртуальный дисплей вместо HWC
7  лаунчер/оболочка гостя → кадры уходят в Surface менеджера
```

MVP доходит до шага 3–4 (`guest-init.sh` запускает `servicemanager`). Шаги 5–7 требуют
доработки: гость должен получить корректные props, `cgroup`-ы (в root-режиме доступны) и
`seccomp`-политику, иначе `system_server` падает на первом же `property_get`.

## 4. Почему не VirtualApp/VMOS-подход

User-space hooking (VirtualApp, VirtualAPK, «мультиаккаунт») **не запускает образ**. Он грузит
APK в *хост-фреймворк*, подменяя `ActivityManager`/`PackageManager` через reflection/hook.
Следствия:

- гость = тот же Android, что и хост. «One UI-стиль» здесь — тема и лаунчер, а не другая система;
- нет второй версии Android, нет второго `system_server`, нет отдельного `/data`;
- изоляция — на уровне UID/папки, не ядра;
- на Android 13+ hooking ломается о `hiddenapi`-ограничения и ужесточённый `PackageManager`.

Поэтому данный подход реализуем, но он **не отвечает на требование «разные образы»** и в проекте
не используется. Это осознанный отказ, а не незнание.

## 5. Графика: Adreno 619 без HWC

Три факта, которые определяют схему:

1. Приложение имеет доступ к GPU: `/dev/kgsl-3d0` — тип `gpu_device`, `untrusted_app` имеет
   `rw_file_perms`. Аппаратный GLES **в домене приложения доступен**.
2. HWC недоступен: дисплеем владеет хостовый SurfaceFlinger, второго «настоящего» экрана нет.
3. Основной путь приложения к GPU — `libEGL_adreno.so`, а он **bionic** (зависит от `libc.so`,
   `liblog`, `libcutils`, `libsync`). glibc/musl rootfs его не загрузит.

Схема, которая следует (и которая реализуема):

```
гость (bionic: GSI)                          менеджер (app)
┌───────────────────────────┐               ┌────────────────────────────┐
│ SurfaceFlinger (гостевой) │               │ SurfaceView (Surface)      │
│  виртуальный дисплей      │   dmabuf fd   │ EGLImageKHR /               │
│  EGL surfaceless + FBO    │ ────────────► │ AHardwareBuffer             │
│  allocator@4 (хостовый)   │  unix socket  │ GLES blit → eglSwapBuffers  │
└───────────────────────────┘  SCM_RIGHTS   └────────────────────────────┘
```

- гость аллоцирует буферы через **хостовый** `allocator`/`mapper4` (тот же gralloc → нулевое
  копирование);
- композитит в FBO (surfaceless EGL), затем отдаёт `native_handle`/`dmabuf` менеджеру через
  `SOCK_SEQPACKET` + `SCM_RIGHTS`;
- менеджер импортирует его (`AHardwareBuffer`/`EGLImage`) и блитит в свой `Surface`.

Это единственная схема, дающая реальное аппаратное ускорение при одном SurfaceFlinger на
устройстве. В MVP реализован только приёмник (`GuestSurface` пишет геометрию Surface в лог) и
описан протокол; нативная часть (`libguestbridge.so`) — следующий этап. **Поэтому renderer
`HOST_GLES` + `LINUX_ROOTFS` заблокирован preflight'ом: glibc-гость не получит GLES вообще.**

## 6. Модель угроз и границы изоляции

| Граница | PROOT_ROOTLESS | LXC_ROOT |
|---|---|---|
| Файловая система | гость видит rootfs + примонтированные пути; `umount` не нужен | гость видит только свои монтирования; `/data` хоста не монтируется |
| UID | UID приложения | root внутри своего ns (без `CLONE_NEWUSER`-маппинга — риск) |
| SELinux | `untrusted_app` (жёстко, но безопасно для хоста) | нужен отдельный домен; без него контейнер либо не стартует, либо живёт в `untrusted_app` |
| Ядро | общее (ptrace-надзор) | общее (это не VM) |
| Выход из изоляции | гость = код приложения, доверие к нему = доверие к приложению | гость-root = root на хосте: **это не песочница**, а способ запустить вторую систему |

Последняя строка — главное, что нужно понимать: контейнер с root внутри на одном ядре не является
границей безопасности. Он изолирует **файлы и сервисы**, а не привилегии.

## 7. Отклонённые альтернативы

| Альтернатива | Причина отказа |
|---|---|
| Waydroid | рассчитан на binder + `lxc` + `ashmem`/`binder` модули ядра; на Android-хосте без root не разворачивается; с root требует отдельного binder и работающего HWC |
| Cuttlefish / QEMU-образ | нужен KVM (нет) или чистый TCG (неиграбельно на 695) |
| AVF (`android.system.virtualmachine`) | нет pKVM в ядре 5.4 |
| chroot без namespaces | нет изоляции PID/IPC/UTS, гостевой `servicemanager` видит хостовые процессы; используется только как часть LXC-пути |
| VirtualApp/VMOS-подход | не запускает образ (см. §4) |
| «Скачать GSI 15 и запустить» | Vendor/ABI-несовместимость, см. §3.2 |

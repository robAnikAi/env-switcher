#!/system/bin/sh
# guest-init.sh - root-side mount supervisor for one guest environment.
#
#   start <rootfs> <width> <height> <dpi> <sessionDir> <logFile> <command> [bind:host[:guest]]...
#   stop  <rootfs>
#
# Safety contract:
#   * every mount target is checked to live under <rootfs>; a mount outside it aborts;
#   * mounts are recorded and removed in reverse order on stop, on SIGTERM and on error;
#   * nothing is ever written to the host /data, /system or /vendor (they are only
#     read-only bind sources);
#   * SELinux is NOT switched off. If the policy blocks the container, the script
#     refuses and reports the denial instead of weakening the host.

set -u
umask 022

log() { printf '%s guest-init: %s\n' "$(date +%H:%M:%S)" "$*"; }
die() { log "FATAL: $*"; exit 90; }

ACTION="${1:-}"

# ---------------------------------------------------------------- guards

guard_target() {
    case "$1" in
        /|/data|/system|/vendor|/dev|/proc|/sys|"") die "refusing to touch host path '$1'" ;;
        "$ROOT"/*) return 0 ;;
        *) die "mount target '$1' is outside rootfs '$ROOT'" ;;
    esac
}

record_mount() { echo "$1" >> "$SESSION_DIR/mounts.list"; }

M() {  # M <source> <target> [mount args...]
    src="$1"; tgt="$2"; shift 2
    guard_target "$tgt"
    mkdir -p "$tgt" 2>/dev/null || die "cannot create $tgt"
    if mount "$@" "$src" "$tgt" 2>>"$SESSION_DIR/mount.err"; then
        record_mount "$tgt"
        log "mounted $src -> $tgt"
        return 0
    fi
    log "WARN: mount $src -> $tgt failed ($(tail -n1 "$SESSION_DIR/mount.err" 2>/dev/null))"
    return 1
}

unmount_all() {
    [ -f "$SESSION_DIR/mounts.list" ] || return 0
    tac "$SESSION_DIR/mounts.list" 2>/dev/null | while IFS= read -r tgt; do
        [ -n "$tgt" ] || continue
        case "$tgt" in "$ROOT"/*) ;; *) continue ;; esac
        umount -l "$tgt" 2>/dev/null && log "unmounted $tgt"
    done
    : > "$SESSION_DIR/mounts.list"
}

# ---------------------------------------------------------------- start

if [ "$ACTION" = "start" ]; then
    ROOT="${2:-}"; W="${3:-720}"; H="${4:-1280}"; DPI="${5:-280}"
    SESSION_DIR="${6:-}"; LOG_FILE="${7:-/dev/null}"; CMD="${8:-/system/bin/sh}"
    shift 8 2>/dev/null || true

    [ -n "$ROOT" ] || die "missing rootfs"
    [ -d "$ROOT" ] || die "rootfs '$ROOT' is not a directory"
    [ -n "$SESSION_DIR" ] || die "missing session dir"
    mkdir -p "$SESSION_DIR" || die "cannot create session dir"
    touch "$SESSION_DIR/mounts.list" "$SESSION_DIR/mount.err"

    case "$ROOT" in
        /|/data|/system|/vendor|/data/data|/storage*) die "rootfs '$ROOT' is a host path" ;;
    esac

    # Remember the session so `stop <rootfs>` can find the mount list later.
    printf '%s\n' "$SESSION_DIR" > "$ROOT/.envswitcher.session" 2>/dev/null \
        || die "rootfs is not writable; cannot store session pointer"

    trap 'log "signal received, cleaning up"; unmount_all; exit 0' INT TERM EXIT

    log "starting guest in $ROOT (${W}x${H}@${DPI})"

    # --- system image: directory or loop-mounted erofs/ext4 image
    mkdir -p "$ROOT/system" "$ROOT/data" "$ROOT/dev" "$ROOT/proc" "$ROOT/sys" \
             "$ROOT/tmp" "$ROOT/mnt" "$ROOT/run"

    SYSTEM_IMG=""
    for candidate in "$ROOT/system.img" "$ROOT/system/system.img"; do
        [ -f "$candidate" ] && SYSTEM_IMG="$candidate" && break
    done
    if [ -n "$SYSTEM_IMG" ]; then
        if mount -t erofs -o ro,loop "$SYSTEM_IMG" "$ROOT/system" 2>>"$SESSION_DIR/mount.err"; then
            record_mount "$ROOT/system"; log "loop-mounted $SYSTEM_IMG (erofs)"
        elif mount -t ext4 -o ro,loop "$SYSTEM_IMG" "$ROOT/system" 2>>"$SESSION_DIR/mount.err"; then
            record_mount "$ROOT/system"; log "loop-mounted $SYSTEM_IMG (ext4)"
        else
            die "cannot loop-mount $SYSTEM_IMG (erofs/ext4 both failed)"
        fi
    fi
    [ -f "$ROOT/system/build.prop" ] || log "WARN: $ROOT/system/build.prop missing - not a GSI rootfs?"

    # --- writable overlay for /system so the guest never mutates the image
    mkdir -p "$ROOT/.ovl/upper" "$ROOT/.ovl/work"
    M "overlay" "$ROOT/.ovl/mnt" -t overlay -o \
        "lowerdir=$ROOT/system,upperdir=$ROOT/.ovl/upper,workdir=$ROOT/.ovl/work" || true

    # --- virtual filesystems
    M "tmpfs" "$ROOT/dev" -t tmpfs -o mode=0755,size=64M
    M "proc" "$ROOT/proc" -t proc
    M "sysfs" "$ROOT/sys" -t sysfs
    M "tmpfs" "$ROOT/tmp" -t tmpfs -o mode=1777,size=256M
    M "tmpfs" "$ROOT/run" -t tmpfs -o mode=0755,size=16M
    M "tmpfs" "$ROOT/data" -t tmpfs -o mode=0771,size=1024M || true

    # --- per-container binder: this is why an Android guest cannot run under proot
    if mkdir -p "$ROOT/dev/binderfs" && mount -t binder binder "$ROOT/dev/binderfs" 2>>"$SESSION_DIR/mount.err"; then
        record_mount "$ROOT/dev/binderfs"
        log "binderfs mounted (isolated service namespace)"
        for dev in binder hwbinder vndbinder; do
            [ -e "$ROOT/dev/binderfs/$dev" ] && ln -sf "/dev/binderfs/$dev" "$ROOT/dev/$dev"
        done
        if [ ! -e "$ROOT/dev/binder" ]; then
            log "WARN: binderfs has no default node; kernel needs BINDER_CTL_ADD. Falling back to host /dev/binder."
            M "/dev/binder" "$ROOT/dev/binder" --bind
            log "WARN: host binder namespace is shared - guest service names will collide with host services."
        fi
    else
        log "WARN: binderfs unavailable; binding host /dev/binder (guest is NOT isolated)"
        M "/dev/binder" "$ROOT/dev/binder" --bind
    fi

    # --- GPU / memory devices the guest framework needs
    for dev in /dev/kgsl-3d0 /dev/dri /dev/dma_heap /dev/ashmem /dev/ion /dev/uhid /dev/net/tun; do
        [ -e "$dev" ] && M "$dev" "$ROOT$dev" --bind
    done

    # --- host vendor partition, read-only: gralloc4/mapper4/EGL for Adreno 619
    if [ -d /vendor ]; then
        M "/vendor" "$ROOT/vendor" --bind -o ro
    fi
    for lib in /vendor/lib64 /vendor/lib /vendor/etc; do
        [ -e "$lib" ] || log "WARN: host $lib missing"
    done

    # --- extra binds from the profile: bind:host[:guest]
    for spec in "$@"; do
        case "$spec" in
            bind:*) spec="${spec#bind:}" ;;
            *) continue ;;
        esac
        host_path="${spec%%:*}"
        guest_path="$host_path"
        case "$spec" in
            *:?*) guest_path="${spec#*:}" ;;
        esac
        [ -e "$host_path" ] || { log "WARN: bind source $host_path missing"; continue; }
        M "$host_path" "$ROOT$guest_path" --bind
    done

    # --- boot marker + guest services
    mkdir -p "$ROOT/data/local/tmp" "$ROOT/dev/socket" "$ROOT/dev/pts"
    chmod 1777 "$ROOT/data/local/tmp" 2>/dev/null

    log "SELinux: $(getenforce 2>/dev/null || echo unknown) - container runs in the caller's domain;"
    log "a Magisk module adding a dedicated domain is required for a fully isolated guest."

    export PATH=/sbin:/system/sbin:/system/bin:/system/xbin
    for svc in /system/bin/servicemanager /system/bin/vndservicemanager /system/bin/hwservicemanager; do
        [ -x "$ROOT$svc" ] || continue
        log "start $svc"
        chroot "$ROOT" "$svc" >>"$LOG_FILE" 2>&1 &
        echo "$! $svc" >> "$SESSION_DIR/pids"
    done

    log "exec: $CMD"
    # The console of the guest command is this process' stdout: the manager streams it.
    chroot "$ROOT" /system/bin/sh -c "$CMD" >>"$LOG_FILE" 2>&1 &
    CHILD=$!
    echo "$CHILD guest" >> "$SESSION_DIR/pids"
    log "guest pid $CHILD"

    wait "$CHILD"
    RC=$?
    log "guest exited with $RC"
    unmount_all
    exit "$RC"
fi

# ---------------------------------------------------------------- stop

if [ "$ACTION" = "stop" ]; then
    ROOT="${2:-}"
    [ -n "$ROOT" ] || die "missing rootfs"
    [ -d "$ROOT" ] || die "rootfs '$ROOT' is not a directory"
    SESSION_DIR="$(cat "$ROOT/.envswitcher.session" 2>/dev/null || true)"
    [ -n "$SESSION_DIR" ] || die "no session recorded in '$ROOT'; nothing to stop"

    if [ -f "$SESSION_DIR/pids" ]; then
        tac "$SESSION_DIR/pids" 2>/dev/null | while read -r pid name; do
            [ -n "$pid" ] || continue
            kill -TERM "$pid" 2>/dev/null && log "TERM $pid ($name)"
        done
        sleep 1
        tac "$SESSION_DIR/pids" 2>/dev/null | while read -r pid name; do
            kill -0 "$pid" 2>/dev/null && kill -KILL "$pid" 2>/dev/null && log "KILL $pid ($name)"
        done
        : > "$SESSION_DIR/pids"
    fi

    unmount_all
    rm -f "$ROOT/.envswitcher.session"
    log "stopped; /data and /vendor untouched"
    exit 0
fi

die "usage: guest-init.sh start|stop ..."

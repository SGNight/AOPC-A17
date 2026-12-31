#!/usr/bin/env bash
#
# Build the folder-backed /AOPC tree for a dual-boot ext4 partition, and
# optionally copy it onto a mounted partition and/or EFI filesystem.
#
#   ./tools/mk-aopc-src.sh
#   ./tools/mk-aopc-src.sh --install /mnt/data --esp /mnt/esp
#
# The layout is /AOPC/{findme,kernel,initrd.img,gpufw.img,system.img,
# vendor.img,metadata/,userdata/,grub.cfg,themes/}. metadata and userdata are
# ordinary directories so they grow with the ext4 partition. The EFI loader
# searches for /AOPC/findme and hands control to /AOPC/grub.cfg. Only the
# loader goes on the EFI filesystem (/EFI/AOPC/grubx64.efi by default), so a
# shared ESP belonging to another Linux install is not overwritten.
#
# --install only creates or updates /AOPC on the target root; it never removes
# other files on that filesystem. Run it with AOPC shut down: replacing
# system.img or vendor.img while loop devices reference them can corrupt a
# running boot.
#
set -euo pipefail

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
KERNEL_SRC="$X86_ROOT/linux"
AOSP_ROOT="$X86_ROOT/android_17"
PRODUCT_OUT="$AOSP_ROOT/out/target/product/aopc"
HOST_BIN="$AOSP_ROOT/out/host/linux-x86/bin"

WORK="${WORK:-$X86_ROOT/out/aopc-src}"
DO_INSTALL=""
ESP_DIR=""
REMOVABLE=0
SRC_DIR="/AOPC"

if [[ -t 1 ]]; then R=$'\e[31m'; G=$'\e[32m'; Y=$'\e[33m'; B=$'\e[1m'; N=$'\e[0m'
else R=''; G=''; Y=''; B=''; N=''; fi
info() { printf '%s==>%s %s\n' "$B" "$N" "$*"; }
ok()   { printf '%s  ok%s %s\n' "$G" "$N" "$*"; }
warn() { printf '%swarn%s %s\n' "$Y" "$N" "$*" >&2; }
die()  { printf '%sfail%s %s\n' "$R" "$N" "$*" >&2; exit 1; }

usage() {
    sed -n '3,17p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --install) DO_INSTALL="${2:?--install needs a mounted partition root}"; shift 2 ;;
        --esp)     ESP_DIR="${2:?--esp needs a mounted EFI filesystem}"; shift 2 ;;
        --removable) REMOVABLE=1; shift ;;
        --out)     WORK="${2:?--out needs a directory}"; shift 2 ;;
        -h|--help) usage; exit 0 ;;
        *) die "unknown argument: $1  (try --help)" ;;
    esac
done

for t in sgdisk mformat mcopy mmd mke2fs truncate dd cpio find; do
    command -v "$t" >/dev/null || die "missing tool: $t"
done
command -v simg2img >/dev/null || [[ -x "$HOST_BIN/simg2img" ]] \
    || die "missing tool: simg2img (install android-sdk-libsparse-utils)"

GRUB_DIR="$X86_ROOT/out/grub"
GRUB_MKSTANDALONE="$GRUB_DIR/bin/grub-mkstandalone"
GRUB_MKIMAGE="$GRUB_DIR/bin/grub-mkimage"
GRUB_MODULES="$GRUB_DIR/modules"
[[ -x "$GRUB_MKSTANDALONE" && -x "$GRUB_MKIMAGE" && -d "$GRUB_MODULES" ]] \
    || die "the port's GRUB is not built: run ./build.sh grub"
GRUB_THEME_SRC="$X86_ROOT/grub-theme"
[[ -d "$GRUB_THEME_SRC" ]] || die "no GRUB theme at $GRUB_THEME_SRC"

BZIMAGE="$KERNEL_SRC/arch/x86/boot/bzImage"
RAMDISK="$PRODUCT_OUT/ramdisk.img"
SYSTEM_IMG="$PRODUCT_OUT/system.img"
VENDOR_IMG="$PRODUCT_OUT/vendor.img"
missing=()
[[ -f "$BZIMAGE"    ]] || missing+=("kernel: $BZIMAGE (run ./build.sh kernel)")
[[ -f "$RAMDISK"    ]] || missing+=("ramdisk.img in $PRODUCT_OUT (run ./build.sh android)")
[[ -f "$SYSTEM_IMG" ]] || missing+=("system.img in $PRODUCT_OUT (run ./build.sh android)")
[[ -f "$VENDOR_IMG" ]] || missing+=("vendor.img in $PRODUCT_OUT (run ./build.sh android)")
if (( ${#missing[@]} )); then
    printf '%s\n' "${missing[@]}" >&2
    die "missing build outputs"
fi

unsparse() {
    local src=$1 dst=$2 simg2img
    simg2img=$(command -v simg2img || echo "$HOST_BIN/simg2img")
    if head -c4 "$src" | od -An -tx1 | grep -qi '3a ff 26 ed'; then
        "$simg2img" "$src" "$dst"
    else
        cp --reflink=auto --sparse=always "$src" "$dst"
    fi
}

AOPC="$WORK/AOPC"
BUILD="$WORK/.build"
mkdir -p "$AOPC" "$AOPC/metadata" "$AOPC/userdata" "$BUILD"

info "packing folder boot tree in $AOPC"
cp -f "$BZIMAGE" "$AOPC/kernel"
cp -f "$RAMDISK" "$AOPC/initrd.img"
unsparse "$SYSTEM_IMG" "$AOPC/system.img"
unsparse "$VENDOR_IMG" "$AOPC/vendor.img"
printf 'AOPC\n' > "$AOPC/findme"

# Reuse mkdisk.sh's firmware set (GPU + radio + ISH) without assembling a disk.
info "building gpufw.img"
WORK="$BUILD" GPUFW_ONLY=1 "$X86_ROOT/tools/mkdisk.sh" \
    || die "GPU firmware build failed"
if [[ -f "$BUILD/gpufw.img" ]]; then
    mv -f "$BUILD/gpufw.img" "$AOPC/gpufw.img"
fi
rm -rf "$BUILD/fwroot"

GPUFW_INITRD=""
NOUVEAU_OVERRIDE=""
if [[ -f "$AOPC/gpufw.img" ]]; then
    GPUFW_INITRD=" $SRC_DIR/gpufw.img"
    if [[ "${NOUVEAU_MODESET:-1}" = "0" ]]; then
        NOUVEAU_OVERRIDE=" nouveau.modeset=0"
    fi
else
    warn "no gpufw.img bundled; boot entries pass nouveau.modeset=0"
    NOUVEAU_OVERRIDE=" nouveau.modeset=0"
fi

# Same menu facts as tools/mkdisk.sh; see docs/11-image-installer.md.
HARDWARE_NAME="qcom"
FSTAB_SUFFIX="aopc"
FAKE_SERIAL="R5CX70A1BCD"
VULKAN_OVERRIDE=""
[[ "${VULKAN_HAL:-}" = "none" ]] && VULKAN_OVERRIDE=" androidboot.vulkan_hal=none"
COMMON_ARGS="root=/dev/ram0 rw SRC=$SRC_DIR androidboot.hardware=${HARDWARE_NAME} androidboot.serialno=${FAKE_SERIAL} androidboot.selinux=permissive${NOUVEAU_OVERRIDE}${KERNEL_EXTRA_ARGS:+ ${KERNEL_EXTRA_ARGS}}"
VERBOSE_ARGS="loglevel=7 printk.devkmsg=on androidboot.aopc_logs=1 earlycon=efifb console=tty0"

rm -rf "$AOPC/themes"
mkdir -p "$AOPC/themes/grub-theme/icons"
cp -f "$GRUB_THEME_SRC/theme.txt" "$GRUB_THEME_SRC/background.jpg" \
      "$GRUB_THEME_SRC/info.png" "$GRUB_THEME_SRC/select_c.png" \
      "$GRUB_THEME_SRC/select_e.png" "$GRUB_THEME_SRC/select_w.png" \
      "$GRUB_THEME_SRC/terminus-14.pf2" "$GRUB_THEME_SRC/unifont-16.pf2" \
      "$GRUB_THEME_SRC/logo.png" "$AOPC/themes/grub-theme/"
cp -f "$GRUB_THEME_SRC/icons/aopc.png" "$AOPC/themes/grub-theme/icons/"

cat > "$AOPC/grub.cfg" <<EOF
set timeout=${GRUB_TIMEOUT:-5}
set default=${GRUB_DEFAULT:-0}

search --file --no-floppy --set=root $SRC_DIR/findme

if [ -f (\$root)$SRC_DIR/themes/grub-theme/theme.txt ]; then
    insmod all_video
    insmod gfxterm
    insmod gfxmenu
    insmod font
    insmod png
    insmod jpeg
    loadfont (\$root)$SRC_DIR/themes/grub-theme/terminus-14.pf2
    loadfont (\$root)$SRC_DIR/themes/grub-theme/unifont-16.pf2
    set gfxmode=1920x1080
    set theme=(\$root)$SRC_DIR/themes/grub-theme/theme.txt
    export theme
    terminal_output gfxterm
fi

submenu "AOPC (Default Vulkan)" --class aopc {
    menuentry "Normal Boot" --class aopc {
        echo "Starting AOPC (Default Vulkan) ..."
        linux  $SRC_DIR/kernel ${COMMON_ARGS} androidboot.fstab_suffix=${FSTAB_SUFFIX}${VULKAN_OVERRIDE} loglevel=4
        initrd $SRC_DIR/initrd.img${GPUFW_INITRD}
    }
    menuentry "Verbose Boot" --class aopc {
        echo "Starting AOPC (Default Vulkan, verbose) ..."
        linux  $SRC_DIR/kernel ${COMMON_ARGS} androidboot.fstab_suffix=${FSTAB_SUFFIX}${VULKAN_OVERRIDE} ${VERBOSE_ARGS}
        initrd $SRC_DIR/initrd.img${GPUFW_INITRD}
    }
}

submenu "AOPC (OpenGL)" --class aopc {
    menuentry "Normal Boot" --class aopc {
        echo "Starting AOPC (OpenGL) ..."
        linux  $SRC_DIR/kernel ${COMMON_ARGS} androidboot.fstab_suffix=${FSTAB_SUFFIX} androidboot.vulkan_hal=none androidboot.aopc_render_gpu=offload loglevel=4
        initrd $SRC_DIR/initrd.img${GPUFW_INITRD}
    }
    menuentry "Verbose Boot" --class aopc {
        echo "Starting AOPC (OpenGL, verbose) ..."
        linux  $SRC_DIR/kernel ${COMMON_ARGS} androidboot.fstab_suffix=${FSTAB_SUFFIX} androidboot.vulkan_hal=none androidboot.aopc_render_gpu=offload ${VERBOSE_ARGS}
        initrd $SRC_DIR/initrd.img${GPUFW_INITRD}
    }
}

submenu "AOPC (AMD/Nvidia GPU)" --class aopc {
    menuentry "Normal Boot" --class aopc {
        echo "Starting AOPC (AMD/Nvidia GPU) ..."
        linux  $SRC_DIR/kernel ${COMMON_ARGS} androidboot.fstab_suffix=${FSTAB_SUFFIX} androidboot.aopc_render_gpu=offload loglevel=4
        initrd $SRC_DIR/initrd.img${GPUFW_INITRD}
    }
    menuentry "Verbose Boot" --class aopc {
        echo "Starting AOPC (AMD/Nvidia GPU, verbose) ..."
        linux  $SRC_DIR/kernel ${COMMON_ARGS} androidboot.fstab_suffix=${FSTAB_SUFFIX} androidboot.aopc_render_gpu=offload ${VERBOSE_ARGS}
        initrd $SRC_DIR/initrd.img${GPUFW_INITRD}
    }
}
EOF

# Self-check the two things that silently break this layout: every entry must
# select the folder boot and carry the fstab suffix, and boot_part_uuid must
# not steer device discovery at missing GPT partitions.
entries=$(grep -c '^ *linux  ' "$AOPC/grub.cfg")
srced=$(grep -cF " SRC=$SRC_DIR " "$AOPC/grub.cfg")
suffixed=$(grep -cF "androidboot.fstab_suffix=${FSTAB_SUFFIX}" "$AOPC/grub.cfg")
if (( entries != 6 || srced != 6 || suffixed != 6 )); then
    die "generated grub.cfg is incomplete (entries=$entries SRC=$srced fstab=$suffixed)"
fi
if grep -q 'boot_part_uuid' "$AOPC/grub.cfg"; then
    die "generated grub.cfg must not carry androidboot.boot_part_uuid"
fi

info "building EFI loader"
cat > "$BUILD/grub-embed.cfg" <<'EOFEMBED'
search --file --no-floppy --set=root /AOPC/findme
if [ -f ($root)/AOPC/grub.cfg ]; then
    configfile ($root)/AOPC/grub.cfg
else
    echo "AOPC: /AOPC/findme has no AOPC/grub.cfg -- cannot boot."
    sleep 30
fi
EOFEMBED
rm -rf "$WORK/EFI"
mkdir -p "$WORK/EFI/AOPC"
"$GRUB_MKSTANDALONE" --grub-mkimage="$GRUB_MKIMAGE" -O x86_64-efi \
    -o "$WORK/EFI/AOPC/grubx64.efi" \
    --modules="part_gpt part_msdos fat ext2 normal linux echo all_video test true sleep search search_fs_file search_label configfile gzio gfxterm gfxmenu font png jpeg" \
    --fonts= --themes= --locales= \
    -d "$GRUB_MODULES" \
    "boot/grub/grub.cfg=$BUILD/grub-embed.cfg" 2>/dev/null
ok "loader $(du -h "$WORK/EFI/AOPC/grubx64.efi" | cut -f1) at $WORK/EFI/AOPC/grubx64.efi"

ok "folder tree ready: $AOPC"
ls -lh "$AOPC/kernel" "$AOPC/initrd.img" "$AOPC"/gpufw.img "$AOPC/system.img" "$AOPC/vendor.img" 2>/dev/null || true

if [[ -n "$DO_INSTALL" ]]; then
    [[ "$DO_INSTALL" = "/" ]] && die "refusing to install into /; pass the mounted ext4 root"
    [[ -d "$DO_INSTALL" ]] || die "install target is not a directory: $DO_INSTALL"
    target="$DO_INSTALL$SRC_DIR"
    for img in system.img vendor.img; do
        if command -v losetup >/dev/null 2>&1 && losetup -j "$target/$img" 2>/dev/null | grep -q .; then
            die "$target/$img is attached to a loop device; boot AOPC down before replacing it"
        fi
    done
    info "installing $SRC_DIR into $DO_INSTALL"
    mkdir -p "$target" "$target/metadata" "$target/userdata" "$target/themes"
    for f in findme kernel initrd.img gpufw.img system.img vendor.img grub.cfg; do
        [[ -f "$AOPC/$f" ]] || continue
        cp --reflink=auto --sparse=always "$AOPC/$f" "$target/$f.tmp"
        mv -f "$target/$f.tmp" "$target/$f"
    done
    rm -rf "$target/themes/grub-theme"
    cp -a "$AOPC/themes/grub-theme" "$target/themes/"
    ok "installed $target (metadata/ and userdata/ preserved)"
fi

if [[ -n "$ESP_DIR" ]]; then
    [[ -d "$ESP_DIR" ]] || die "ESP target is not a directory: $ESP_DIR"
    if (( REMOVABLE )); then
        esp_loader="$ESP_DIR/EFI/BOOT/BOOTX64.EFI"
    else
        esp_loader="$ESP_DIR/EFI/AOPC/grubx64.efi"
    fi
    info "installing EFI loader to $esp_loader"
    mkdir -p "$(dirname "$esp_loader")"
    cp -f "$WORK/EFI/AOPC/grubx64.efi" "$esp_loader"
    ok "EFI loader installed; boot the /AOPC filesystem through it"
    if (( ! REMOVABLE )); then
        echo "    add an EFI boot entry, e.g.:"
        echo "    efibootmgr --create --disk /dev/sdX --part N --label AOPC --loader '\\EFI\\AOPC\\grubx64.efi'"
    fi
fi

if [[ -z "$DO_INSTALL" && -z "$ESP_DIR" ]]; then
    echo
    echo "    copy the tree:   $0 --install /mnt/ext4"
    echo "    install loader:  $0 --esp /mnt/esp"
    echo "    removable USB:   $0 --esp /mnt/esp --removable"
fi

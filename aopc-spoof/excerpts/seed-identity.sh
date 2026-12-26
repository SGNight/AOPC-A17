# The port's identity: the property table and the list of packages that carry
# it.  The image carries both (device.mk copies them into /system/etc/aopc/),
# and they live under /data/aopc/identity/, root-only.
#
# The DIRECTORY is 0700 and the files are 0600, and that is the boundary that
# keeps the game out: on this port every app runs in u:r:zygote:s0 -- the
# zygote that reads them and the game alike -- so the SELinux rules cannot
# tell them apart, and the DAC modes are what do.  A file created inside a
# 0700 directory stays unreachable whatever its own mode says.
#
# identity.env is the image's table, so it is refreshed at every boot: an
# image update has to carry the new table.  identity.apps is the player's list
# -- the daemon writes it -- so an existing file is NOT overwritten.
IDENTITY_DIR=/data/aopc/identity
if mkdir -p "$IDENTITY_DIR" && chmod 700 "$IDENTITY_DIR"; then
    if [ -f /system/etc/aopc/identity.env ]; then
        install -m 0600 -o root -g root /system/etc/aopc/identity.env "$IDENTITY_DIR/identity.env"
    fi
    if [ ! -f "$IDENTITY_DIR/identity.apps" ] && [ -f /system/etc/aopc/identity.apps ]; then
        install -m 0600 -o root -g root /system/etc/aopc/identity.apps "$IDENTITY_DIR/identity.apps"
    fi
    # The run record: one line per armed process start, written by the
    # zygote.  It is a boot's worth, so it is emptied here: a record that
    # grows for ever is a partition that fills.
    : > "$IDENTITY_DIR/runs.log" 2>/dev/null && chmod 0600 "$IDENTITY_DIR/runs.log"
    log -t "$TAG" "identity: the table and the app list are in $IDENTITY_DIR"
fi

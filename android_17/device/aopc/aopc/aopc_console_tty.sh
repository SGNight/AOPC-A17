#!/system/bin/sh
#
# aopc_console_tty -- shell on a virtual console for Alt+Fn switching.
# Usage: aopc_console_tty.sh tty2 (argv, not -c: init passes service args
# space-separated with NO quote processing, so an inline -c string arrives
# with literal quotes and dies instantly -- restart-looping the service).
# Same domain/groups as the `console` service; needs /dev/ttyN from CONFIG_VT.
exec /system/bin/sh -i 0<>"/dev/$1" 1>&0 2>&0

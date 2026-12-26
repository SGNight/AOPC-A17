savedcmd_aopc-view.mod := printf '%s\n'   aopc-view.o | awk '!x[$$0]++ { print("./"$$0) }' > aopc-view.mod

# The AOPC Help app: the operating system's own guide.
#
# The sources live in aopc-help/ at the repo root and are staged into
# vendor/aopc/aopchelp/ by tools/stage-aopchelp.sh before the android build, because
# Soong does not see the repo root. The product package is declared here, and
# device.mk inherits this file.
#
# It is an ordinary system app: not privileged, no allowlist entry, no permission.
PRODUCT_PACKAGES += AopcHelp

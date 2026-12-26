#
# Bare-metal x86_64 PC target for AOSP 17.
# See docs/01-design.md
#

PRODUCT_MAKEFILES := \
    $(LOCAL_DIR)/aopc/aopc.mk

COMMON_LUNCH_CHOICES := \
    aopc-trunk_staging-userdebug \
    aopc-trunk_staging-eng

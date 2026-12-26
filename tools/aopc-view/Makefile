# aopc-view -- an out-of-tree kernel module for the port.
#
# It is built against the port's OWN kernel tree (linux/), with the same
# release string the running kernel reports, so the vermagic matches and
# the module loads without a reboot and without a rebuild of the kernel.
#
#   make KDIR=/path/to/linux KERNELRELEASE=7.3.7-android17-9-... modules

obj-m += aopc-view.o

KDIR ?= ../../linux
KERNELRELEASE ?= 7.3.11-android17-9-00042-GSM.gc2a9c6a6d4b9-abi64

# The kernel tree is built with the AOSP clang (LLVM=1), and the module is
# built with the same toolchain: a module compiled with a different
# compiler still loads, but there is no reason to make the two differ.
EXTRA_CFLAGS += -Wall -Wno-unused-parameter

.PHONY: all clean modules

all: modules

modules:
	$(MAKE) -C $(KDIR) M=$(CURDIR) KERNELRELEASE=$(KERNELRELEASE) LLVM=1 modules

clean:
	$(MAKE) -C $(KDIR) M=$(CURDIR) KERNELRELEASE=$(KERNELRELEASE) clean

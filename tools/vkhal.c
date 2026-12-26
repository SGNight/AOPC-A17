/*
 * vkhal -- ask ONE Vulkan HAL what it is, without going through the loader.
 *
 * tools/vkprobe.c asks the port's own stack (the AOSP loader, which picks
 * the HAL by name). That answers "which driver does the port use on this
 * machine". It cannot answer the other question this port has to answer:
 * what happens to the HALs that are NOT this machine's.
 *
 * The port ships three Vulkan drivers -- ANV (Intel), NVK (NVIDIA) and RADV
 * (AMD) -- and exactly one of them can match the GPU in front of the
 * machine. The loader does not fall through: it dlopens the HAL, calls
 * hw_get_module on it, and if that HAL has no device the app has no Vulkan
 * device at all, with no second attempt. So a HAL that is present but
 * mismatched has to be harmless, and the only way to know is to load it and
 * ask.
 *
 * This loads a driver file as an ICD (vk_icdGetInstanceProcAddr), creates
 * an instance through it, and enumerates the devices. The answers are:
 *
 *   1 device   the driver matches this machine's GPU
 *   0 devices  the driver loaded, found no GPU of its own, and said so
 *   a crash    the driver is broken -- and it would take the loader with it
 *
 * Build (the NDK is already in the tree for the Mesa build):
 *
 *   TC=out/mesa/ndk/android-ndk-r27c/toolchains/llvm/prebuilt/linux-x86_64
 *   $TC/bin/clang --target=x86_64-linux-android31 --sysroot=$TC/sysroot \
 *       -O2 -o /tmp/vkhal tools/vkhal.c -ldl
 *   adb push /tmp/vkhal /data/local/tmp/ && adb shell chmod 755 /data/local/tmp/vkhal
 *   adb shell /data/local/tmp/vkhal /vendor/lib64/hw/vulkan.amd.so
 */

#define _GNU_SOURCE
#include <dlfcn.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <vulkan/vulkan.h>

/* The ICD interface is not in the NDK's headers (vulkan_icd.h is not
 * shipped), and it is the only way to talk to a driver file directly. */
typedef PFN_vkVoidFunction (VKAPI_PTR *PFN_vk_icdGetInstanceProcAddr)(VkInstance instance,
                                                                      const char *pName);

int main(int argc, char **argv)
{
    if (argc < 2) {
        fprintf(stderr, "usage: %s /path/to/vulkan.HAL.so\n", argv[0]);
        return 2;
    }
    const char *path = argv[1];

    /* Unbuffered: a probe that crashes must still have printed what it saw. */
    setvbuf(stdout, NULL, _IONBF, 0);

    void *h = dlopen(path, RTLD_NOW | RTLD_LOCAL);
    if (!h) {
        printf("%s: dlopen FAILED: %s\n", path, dlerror());
        return 1;
    }
    printf("%s: loaded\n", path);

    PFN_vk_icdGetInstanceProcAddr icd =
        (PFN_vk_icdGetInstanceProcAddr)dlsym(h, "vk_icdGetInstanceProcAddr");
    if (!icd) {
        printf("%s: no vk_icdGetInstanceProcAddr -- not a Vulkan ICD\n", path);
        return 1;
    }

    PFN_vkCreateInstance create = (PFN_vkCreateInstance)icd(NULL, "vkCreateInstance");
    if (!create) {
        printf("%s: no vkCreateInstance -- not a Vulkan driver\n", path);
        return 1;
    }

    VkApplicationInfo ai = { .sType = VK_STRUCTURE_TYPE_APPLICATION_INFO,
                             .apiVersion = VK_API_VERSION_1_3 };
    VkInstanceCreateInfo ci = { .sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO,
                                .pApplicationInfo = &ai };
    VkInstance inst = VK_NULL_HANDLE;
    VkResult r = create(&ci, NULL, &inst);
    printf("%s: vkCreateInstance -> %d (%s)\n", path, (int)r,
           r == VK_SUCCESS ? "OK" : "FAIL");
    if (r != VK_SUCCESS)
        return 2;

    PFN_vkEnumeratePhysicalDevices enumdev =
        (PFN_vkEnumeratePhysicalDevices)icd(inst, "vkEnumeratePhysicalDevices");
    PFN_vkGetPhysicalDeviceProperties2 getp2 =
        (PFN_vkGetPhysicalDeviceProperties2)icd(inst, "vkGetPhysicalDeviceProperties2");
    if (!enumdev || !getp2) {
        printf("%s: the instance has no enumerate/properties entry point\n", path);
        return 3;
    }

    uint32_t n = 0;
    enumdev(inst, &n, NULL);
    printf("%s: physical devices: %u\n", path, n);
    if (!n) {
        printf("%s: ZERO devices -- loaded, no GPU of its own, and it said so\n", path);
        return 0;
    }

    VkPhysicalDevice devs[8];
    if (n > 8)
        n = 8;
    enumdev(inst, &n, devs);
    for (uint32_t i = 0; i < n; i++) {
        VkPhysicalDeviceProperties2 p2 = { .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2 };
        getp2(devs[i], &p2);
        printf("  [%u] %s  vendorID=0x%04x deviceID=0x%04x api=%u.%u.%u\n", i,
               p2.properties.deviceName, p2.properties.vendorID, p2.properties.deviceID,
               VK_VERSION_MAJOR(p2.properties.apiVersion),
               VK_VERSION_MINOR(p2.properties.apiVersion),
               VK_VERSION_PATCH(p2.properties.apiVersion));
    }
    return 0;
}

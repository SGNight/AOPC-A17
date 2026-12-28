/*
 * vkprobe -- ask the Vulkan HAL what it actually is, from outside any app.
 *
 * This exists because the obvious ways to answer "did the game get a Vulkan
 * device?" are all closed here:
 *
 *   the app's stderr   zygote gives an app no controlling tty and Android does
 *                      not route native stderr to logcat (log.redirect-stdio
 *                      only covers the Java System.out/err streams), so
 *                      Mesa's and ANV's diagnostics are discarded.
 *   attach a debugger  frida-server cannot attach to a houdini process at all
 *                      (frida.TimedOutError waiting for stop), so libvulkan's
 *                      calls inside an arm64-v8a game are unobservable.
 *   dumpsys            reports surfaces, not drivers; a black SurfaceView
 *                      looks identical whether Vulkan failed or never ran.
 *
 * So instead of watching the game, ask the HAL directly. Runs as shell, needs
 * no app, and separates "the driver is broken" from "the driver was never
 * used" -- the distinction that matters, and the one a screenshot cannot make.
 *
 * Build (the NDK is already in the tree for the Mesa build):
 *
 *   TC=out/mesa/ndk/android-ndk-r27c/toolchains/llvm/prebuilt/linux-x86_64
 *   $TC/bin/x86_64-linux-android29-clang -O1 -o vkprobe tools/vkprobe.c -lvulkan
 *   adb push vkprobe /data/local/tmp/ && adb shell chmod 755 /data/local/tmp/vkprobe
 *   adb shell /data/local/tmp/vkprobe
 *
 * What a working HAL prints, measured on the HP's UHD 620 with Mesa's ANV:
 *
 *   vkCreateInstance(android_surface) -> 0
 *   physical devices: 1
 *     [0] Intel(R) UHD Graphics 620 (KBL GT2)  api=1.3.346 ... type=1
 *   queue families=1 graphics=1
 *
 * Zero physical devices with vkCreateInstance succeeding is the signature of a
 * HAL that exists but matches no GPU -- `vulkan.nouveau.so` on an Intel laptop,
 * which is what made Angry Birds 2 render black for weeks. That is a different
 * failure from vkCreateInstance returning non-zero (no HAL at all).
 */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <vulkan/vulkan.h>

static int has_ext(const VkExtensionProperties *p, uint32_t n, const char *want) {
    for (uint32_t i = 0; i < n; i++)
        if (!strcmp(p[i].extensionName, want)) return 1;
    return 0;
}

int main(void) {
    /* Unbuffered: a probe that crashes must still have printed what it saw.
     */
    setvbuf(stdout, NULL, _IONBF, 0);

    /* VK_KHR_android_surface is what Unity's swapchain path needs; asking for
     * it at instance creation proves the ICD implements Android WSI rather than
     * being a desktop build that happens to enumerate a device. */
    uint32_t n = 0;
    vkEnumerateInstanceExtensionProperties(NULL, &n, NULL);
    VkExtensionProperties *ie = calloc(n ? n : 1, sizeof(*ie));
    vkEnumerateInstanceExtensionProperties(NULL, &n, ie);
    printf("instance extensions: %u  android_surface=%d\n", n,
           has_ext(ie, n, "VK_KHR_android_surface"));

    /* The api version an application asks for is the version the driver will
     * answer for: a 1.0 application gets no 1.1 command, and asking for
     * vkGetPhysicalDeviceProperties2 on a 1.0 instance is asking for a
     * function the driver is right to refuse.  A game asks for what it uses,
     * so the probe asks for 1.3 -- and the port's loader calls the driver's
     * table without a NULL check, so a 1.0 probe crashes it (measured
     * 2026-12-04, the crash is in the loader, not in the driver). */
    VkApplicationInfo ai = { .sType = VK_STRUCTURE_TYPE_APPLICATION_INFO,
                             .apiVersion = VK_API_VERSION_1_3 };
    const char *want[] = { "VK_KHR_android_surface" };
    VkInstanceCreateInfo ci = { .sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO,
                                .pApplicationInfo = &ai,
                                .enabledExtensionCount = 1,
                                .ppEnabledExtensionNames = want };
    VkInstance inst;
    VkResult r = vkCreateInstance(&ci, NULL, &inst);
    printf("vkCreateInstance(android_surface) -> %d (%s)\n", r,
           r == VK_SUCCESS ? "OK" : "FAIL");
    if (r != VK_SUCCESS) {
        /* still worth reporting a device list without the extension */
        ci.enabledExtensionCount = 0;
        if (vkCreateInstance(&ci, NULL, &inst) != VK_SUCCESS) return 1;
    }

    uint32_t pd_n = 0;
    vkEnumeratePhysicalDevices(inst, &pd_n, NULL);
    printf("physical devices: %u\n", pd_n);
    if (!pd_n) return 2;

    VkPhysicalDevice *pd = calloc(pd_n, sizeof(*pd));
    vkEnumeratePhysicalDevices(inst, &pd_n, pd);
    for (uint32_t i = 0; i < pd_n; i++) {
        /* The identity is eight fields and they live in two structures: the
         * vendor id, device id, device type, driver version and name in
         * VkPhysicalDeviceProperties, and the driver id, driver name and
         * driver info in VkPhysicalDeviceDriverProperties.  A probe that
         * printed only the first three would miss most of what a game reads. */
        VkPhysicalDeviceDriverProperties drv = {
            .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DRIVER_PROPERTIES,
        };
        VkPhysicalDeviceProperties2 p2 = {
            .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2,
            .pNext = &drv,
        };
        vkGetPhysicalDeviceProperties2(pd[i], &p2);
        const VkPhysicalDeviceProperties *p = &p2.properties;

        printf("  [%u] %s  api=%u.%u.%u driver=0x%08x type=%d vendor=0x%04x\n", i, p->deviceName,
               VK_VERSION_MAJOR(p->apiVersion), VK_VERSION_MINOR(p->apiVersion),
               VK_VERSION_PATCH(p->apiVersion), p->driverVersion, p->deviceType,
               p->vendorID);
        printf("       deviceID=0x%04x driverID=%u\n", p->deviceID, (unsigned)drv.driverID);
        /* The driver's name and info carry newlines, so they are printed with
         * the newline written out: a name that runs into the next line would
         * hide half of it. */
        printf("       driverName=\"");
        for (const char *c = drv.driverName; *c; c++)
            putchar(*c == '\n' ? '|' : *c);
        printf("\"\n");
        printf("       driverInfo=\"");
        for (const char *c = drv.driverInfo; *c; c++)
            putchar(*c == '\n' ? '|' : *c);
        printf("\"\n");
    }

    /* A device with no graphics queue is enumerable and unusable; ANV exposes
     * exactly one queue family, so >0 here is the cheap usability check. */
    uint32_t qn = 0;
    vkGetPhysicalDeviceQueueFamilyProperties(pd[0], &qn, NULL);
    VkQueueFamilyProperties *q = calloc(qn ? qn : 1, sizeof(*q));
    vkGetPhysicalDeviceQueueFamilyProperties(pd[0], &qn, q);
    printf("queue families=%u graphics=%d\n", qn,
           (qn && (q[0].queueFlags & VK_QUEUE_GRAPHICS_BIT)) ? 1 : 0);
    return 0;
}

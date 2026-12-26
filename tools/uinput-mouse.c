/*
 * uinput-mouse -- a mouse with all eight buttons, for the device test.
 *
 * Why this exists: the port's mouse support is about the buttons the framework
 * names and the ones it does not. A real mouse is the obvious way to test it,
 * but the test then depends on which mouse is plugged in, whether it is
 * plugged in at all, and which of its buttons the kernel was told about. A
 * laptop has no mouse at all, and a Synaptics touchpad is a TOUCHPAD device:
 * its buttons go through TouchpadInputMapper, not the CursorInputMapper a
 * mouse goes through, so it cannot exercise the path the mapper cares about.
 *
 * So the test creates the mouse it needs. uinput is the kernel's own way of
 * making an input device, and the framework sees it exactly as it sees a USB
 * mouse: REL_X/REL_Y with no absolute axes means InputDeviceClass::CURSOR,
 * which means CursorInputMapper, which means the same
 * AMOTION_EVENT_ACTION_BUTTON_PRESS events a real mouse produces.
 *
 * All eight buttons are advertised, and that is the point:
 *
 *   BTN_LEFT    BTN_RIGHT    BTN_MIDDLE   -> PRIMARY, SECONDARY, TERTIARY
 *   BTN_SIDE    BTN_BACK                 -> both BUTTON_BACK
 *   BTN_FORWARD BTN_EXTRA                -> both BUTTON_FORWARD
 *   BTN_TASK
 *
 * The kernel drops an EV_KEY code a device does not advertise
 * (is_event_supported() in drivers/input/input.c), so a device that claimed
 * only BTN_LEFT..BTN_MIDDLE could never produce a side button event at all.
 *
 * The helper reads commands on stdin and writes events to the device it
 * created:
 *
 *   btn <code> <value>   a button press (1) or release (0)
 *   rel <axis> <value>   REL_X (0) or REL_Y (1) movement
 *   sleep <ms>           wait
 *   quit                 tear the device down and exit
 *
 * With --hold it creates the device, prints the event node it landed on and
 * then stays alive until it is killed, so the events can be sent with
 * sendevent instead. Both ways work; the stdin way sends a SYN_REPORT after
 * every event, which is what the input core needs before a handler sees
 * anything (input_pass_values() only runs on a flush), and sendevent has to
 * send one itself.
 *
 * Build (the NDK the Mesa build already puts in the tree):
 *
 *   TC=out/mesa/ndk/android-ndk-r27c/toolchains/llvm/prebuilt/linux-x86_64
 *   $TC/bin/x86_64-linux-android29-clang -O1 -o uinput-mouse tools/uinput-mouse.c
 *   adb push uinput-mouse /data/local/tmp/ && adb shell chmod 755 /data/local/tmp/uinput-mouse
 */
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include <dirent.h>
#include <linux/input.h>
#include <linux/uinput.h>
#include <sys/ioctl.h>

/* The buttons a mouse can have, in the order the kernel numbers them. */
static const int kButtons[] = {
        BTN_LEFT, BTN_RIGHT, BTN_MIDDLE, BTN_SIDE,
        BTN_BACK, BTN_FORWARD, BTN_EXTRA, BTN_TASK,
};

#define DEVICE_NAME "AOPC Test Mouse"

/**
 * The event node the new device landed on.
 *
 * <p>The kernel picks the number, and it is not the one the helper would
 * guess: the framework finds devices by name, but a test that wants to send
 * events needs the node. So it is looked up by the name the device was
 * created with.
 */
static void find_node(char* out, size_t size) {
    DIR* dir = opendir("/dev/input");
    if (dir == NULL) {
        return;
    }
    const struct dirent* entry;
    while ((entry = readdir(dir)) != NULL) {
        if (strncmp(entry->d_name, "event", 5) != 0) {
            continue;
        }
        char path[64];
        snprintf(path, sizeof(path), "/dev/input/%s", entry->d_name);
        const int fd = open(path, O_RDONLY | O_NONBLOCK);
        if (fd < 0) {
            continue;
        }
        char name[256] = {0};
        if (ioctl(fd, EVIOCGNAME(sizeof(name)), name) >= 0 &&
                strcmp(name, DEVICE_NAME) == 0) {
            snprintf(out, size, "%s", path);
            close(fd);
            closedir(dir);
            return;
        }
        close(fd);
    }
    closedir(dir);
}

static void emit(int fd, unsigned int type, int code, int value) {
    struct input_event event;
    memset(&event, 0, sizeof(event));
    event.type = type;
    event.code = code;
    event.value = value;
    if (write(fd, &event, sizeof(event)) < 0) {
        fprintf(stderr, "uinput-mouse: write: %s\n", strerror(errno));
        exit(1);
    }
}

int main(int argc, char** argv) {
    const int hold = argc > 1 && strcmp(argv[1], "--hold") == 0;

    const int fd = open("/dev/uinput", O_WRONLY | O_NONBLOCK);
    if (fd < 0) {
        fprintf(stderr, "uinput-mouse: open /dev/uinput: %s\n", strerror(errno));
        return 1;
    }

    if (ioctl(fd, UI_SET_EVBIT, EV_KEY) < 0 ||
            ioctl(fd, UI_SET_EVBIT, EV_REL) < 0 ||
            ioctl(fd, UI_SET_EVBIT, EV_SYN) < 0) {
        fprintf(stderr, "uinput-mouse: UI_SET_EVBIT: %s\n", strerror(errno));
        return 1;
    }
    for (size_t i = 0; i < sizeof(kButtons) / sizeof(kButtons[0]); i++) {
        if (ioctl(fd, UI_SET_KEYBIT, kButtons[i]) < 0) {
            fprintf(stderr, "uinput-mouse: UI_SET_KEYBIT %d: %s\n", kButtons[i],
                    strerror(errno));
            return 1;
        }
    }
    if (ioctl(fd, UI_SET_RELBIT, REL_X) < 0 ||
            ioctl(fd, UI_SET_RELBIT, REL_Y) < 0) {
        fprintf(stderr, "uinput-mouse: UI_SET_RELBIT: %s\n", strerror(errno));
        return 1;
    }

    struct uinput_setup setup;
    memset(&setup, 0, sizeof(setup));
    /* The name shows up in dumpsys input, so a stray device is traceable. */
    snprintf(setup.name, sizeof(setup.name), "%s", DEVICE_NAME);
    setup.id.bustype = BUS_VIRTUAL;
    setup.id.vendor = 0x1d6b;
    setup.id.product = 0x0002;
    setup.id.version = 0x0001;
    if (ioctl(fd, UI_DEV_SETUP, &setup) < 0) {
        fprintf(stderr, "uinput-mouse: UI_DEV_SETUP: %s\n", strerror(errno));
        return 1;
    }
    if (ioctl(fd, UI_DEV_CREATE) < 0) {
        fprintf(stderr, "uinput-mouse: UI_DEV_CREATE: %s\n", strerror(errno));
        return 1;
    }

    /* The device only appears in /dev/input once the kernel has read the
     * descriptor, so anyone looking for it needs it to exist first. */
    sleep(1);
    char node[64] = {0};
    find_node(node, sizeof(node));
    printf("ready %s\n", node[0] != '\0' ? node : "(no node)");
    fflush(stdout);

    if (hold) {
        /* Stay alive: the device exists as long as this process does. */
        for (;;) {
            sleep(3600);
        }
    }

    char line[128];
    while (fgets(line, sizeof(line), stdin) != NULL) {
        char command[16] = {0};
        int first = 0;
        int second = 0;
        const int fields = sscanf(line, "%15s %d %d", command, &first, &second);
        if (fields < 1) {
            continue;
        }
        if (strcmp(command, "btn") == 0 && fields >= 3) {
            emit(fd, EV_KEY, first, second);
        } else if (strcmp(command, "rel") == 0 && fields >= 3) {
            emit(fd, EV_REL, first, second);
        } else if (strcmp(command, "sleep") == 0 && fields >= 2) {
            usleep((useconds_t)first * 1000);
            continue;
        } else if (strcmp(command, "quit") == 0) {
            break;
        } else if (command[0] == '#') {
            continue;
        } else {
            fprintf(stderr, "uinput-mouse: bad command: %s", line);
            continue;
        }
        emit(fd, EV_SYN, SYN_REPORT, 0);
        fflush(stdout);
    }

    ioctl(fd, UI_DEV_DESTROY);
    close(fd);
    return 0;
}

/*
 * uinput-keyboard -- a keyboard, for the tests that need to press a key.
 *
 * Why this exists: the mapper only sees the keys that come from a real device.
 * `adb shell input keyevent` goes through InputManager.injectInputEvent, which
 * is the *dispatch* path, and the mapper is called from InputDispatcher's
 * dispatchKey() -- the *hardware* path. So an event injected over adb never
 * reaches the engine, and a test that presses a key over adb measures
 * nothing: the counter stays at zero and the key looks broken.
 *
 * (Measured 2026-11-17 on the live port: `input keyevent 41` left the
 * mapper's injected counter at 0, and so did a plain tap on KEYCODE_F. The
 * mapper was armed and the layout held the binding. The key never arrived.)
 *
 * uinput is the kernel's own way of making an input device, and the framework
 * sees it exactly as it sees a USB keyboard: a device with key capabilities
 * and no axes or relative axes is InputDeviceClass::KEYBOARD, which means
 * AINPUT_SOURCE_KEYBOARD, which is what the mapper's device classifier calls
 * a keyboard -- the kind that may drive a binding.
 *
 * The kernel drops an EV_KEY code a device does not advertise
 * (is_event_supported() in drivers/input/input.c), so the keys a layout uses
 * have to be advertised before they can be sent.
 *
 * The helper reads commands on stdin and writes events to the device it
 * created:
 *
 *   key <code> <value>   a key press (1) or release (0), by Linux key code
 *   type <name>          a key press and release of a named key
 *   sleep <ms>           wait
 *   quit                 tear the device down and exit
 *
 * With --hold it creates the device, prints the event node it landed on and
 * then stays alive until it is killed, so the keys can be sent with sendevent
 * instead. Both ways work; the stdin way sends a SYN_REPORT after every
 * event, which is what the input core needs before a handler sees anything
 * (input_pass_values() only runs on a flush), and sendevent has to send one
 * itself.
 *
 * Build (a static binary: the port is Android, and a static one does not care
 * which libc it was built against):
 *
 *   gcc -O1 -static -o uinput-keyboard tools/uinput-keyboard.c
 *   adb push uinput-keyboard /data/local/tmp/ && adb shell chmod 755 /data/local/tmp/uinput-keyboard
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

/*
 * The keys the helper advertises.
 *
 * The letters, the digits, and the keys a layout is written with: the
 * modifiers, the space bar, the brackets and the punctuation around them.
 * A key that is not on this list cannot be sent, because the kernel drops an
 * event the device did not claim.
 */
static const int kKeys[] = {
        KEY_ESC, KEY_1, KEY_2, KEY_3, KEY_4, KEY_5, KEY_6, KEY_7, KEY_8, KEY_9,
        KEY_0, KEY_MINUS, KEY_EQUAL, KEY_BACKSPACE, KEY_TAB,
        KEY_Q, KEY_W, KEY_E, KEY_R, KEY_T, KEY_Y, KEY_U, KEY_I, KEY_O, KEY_P,
        KEY_LEFTBRACE, KEY_RIGHTBRACE, KEY_ENTER, KEY_LEFTCTRL,
        KEY_A, KEY_S, KEY_D, KEY_F, KEY_G, KEY_H, KEY_J, KEY_K, KEY_L,
        KEY_SEMICOLON, KEY_APOSTROPHE, KEY_GRAVE, KEY_LEFTSHIFT, KEY_BACKSLASH,
        KEY_Z, KEY_X, KEY_C, KEY_V, KEY_B, KEY_N, KEY_M,
        KEY_COMMA, KEY_DOT, KEY_SLASH, KEY_RIGHTSHIFT, KEY_KPASTERISK,
        KEY_LEFTALT, KEY_SPACE, KEY_CAPSLOCK, KEY_F1, KEY_F2, KEY_F3, KEY_F4,
        KEY_F5, KEY_F6, KEY_F7, KEY_F8, KEY_F9, KEY_F10, KEY_F11, KEY_F12,
        KEY_UP, KEY_LEFT, KEY_RIGHT, KEY_DOWN, KEY_PAUSE, KEY_DELETE,
        KEY_LEFTMETA, KEY_RIGHTMETA, KEY_COMPOSE, KEY_POWER, KEY_MENU,
};

/*
 * The names the "type" command understands.
 *
 * The names are the Android keycode names without the KEYCODE_ prefix, which
 * is what a layout writes: a layout says KEYCODE_GRAVE, and the kernel says
 * KEY_GRAVE, and the two are the same number. The mapping is the one the
 * platform itself uses (KeyEvent.keyCodeFromString), so a name here means the
 * key it means everywhere else.
 */
static const struct {
        const char* name;
        int code;
} kNames[] = {
        {"GRAVE", KEY_GRAVE},
        {"SPACE", KEY_SPACE},
        {"ENTER", KEY_ENTER},
        {"ESCAPE", KEY_ESC},
        {"TAB", KEY_TAB},
        {"BACKSPACE", KEY_BACKSPACE},
        {"COMMA", KEY_COMMA},
        {"PERIOD", KEY_DOT},
        {"SLASH", KEY_SLASH},
        {"SEMICOLON", KEY_SEMICOLON},
        {"APOSTROPHE", KEY_APOSTROPHE},
        {"MINUS", KEY_MINUS},
        {"PLUS", KEY_EQUAL},
        {"EQUALS", KEY_EQUAL},
        {"LEFT_BRACKET", KEY_LEFTBRACE},
        {"RIGHT_BRACKET", KEY_RIGHTBRACE},
        {"BACKSLASH", KEY_BACKSLASH},
        {"SHIFT_LEFT", KEY_LEFTSHIFT},
        {"SHIFT_RIGHT", KEY_RIGHTSHIFT},
        {"CTRL_LEFT", KEY_LEFTCTRL},
        {"ALT_LEFT", KEY_LEFTALT},
        {"META_LEFT", KEY_LEFTMETA},
        {"A", KEY_A}, {"B", KEY_B}, {"C", KEY_C}, {"D", KEY_D}, {"E", KEY_E},
        {"F", KEY_F}, {"G", KEY_G}, {"H", KEY_H}, {"I", KEY_I}, {"J", KEY_J},
        {"K", KEY_K}, {"L", KEY_L}, {"M", KEY_M}, {"N", KEY_N}, {"O", KEY_O},
        {"P", KEY_P}, {"Q", KEY_Q}, {"R", KEY_R}, {"S", KEY_S}, {"T", KEY_T},
        {"U", KEY_U}, {"V", KEY_V}, {"W", KEY_W}, {"X", KEY_X}, {"Y", KEY_Y},
        {"Z", KEY_Z},
        {"0", KEY_0}, {"1", KEY_1}, {"2", KEY_2}, {"3", KEY_3}, {"4", KEY_4},
        {"5", KEY_5}, {"6", KEY_6}, {"7", KEY_7}, {"8", KEY_8}, {"9", KEY_9},
        {"DPAD_UP", KEY_UP}, {"DPAD_DOWN", KEY_DOWN},
        {"DPAD_LEFT", KEY_LEFT}, {"DPAD_RIGHT", KEY_RIGHT},
};

#define DEVICE_NAME "AOPC Test Keyboard"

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
        char path[320];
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

/** The code a name stands for, or zero when the name is not one of them. */
static int code_of(const char* name) {
    for (size_t i = 0; i < sizeof(kNames) / sizeof(kNames[0]); i++) {
        if (strcmp(kNames[i].name, name) == 0) {
            return kNames[i].code;
        }
    }
    return 0;
}

static void emit(int fd, unsigned int type, int code, int value) {
    struct input_event event;
    memset(&event, 0, sizeof(event));
    event.type = type;
    event.code = code;
    event.value = value;
    if (write(fd, &event, sizeof(event)) < 0) {
        fprintf(stderr, "uinput-keyboard: write: %s\n", strerror(errno));
        exit(1);
    }
}

int main(int argc, char** argv) {
    const int hold = argc > 1 && strcmp(argv[1], "--hold") == 0;

    const int fd = open("/dev/uinput", O_WRONLY | O_NONBLOCK);
    if (fd < 0) {
        fprintf(stderr, "uinput-keyboard: open /dev/uinput: %s\n", strerror(errno));
        return 1;
    }

    if (ioctl(fd, UI_SET_EVBIT, EV_KEY) < 0 || ioctl(fd, UI_SET_EVBIT, EV_SYN) < 0) {
        fprintf(stderr, "uinput-keyboard: UI_SET_EVBIT: %s\n", strerror(errno));
        return 1;
    }
    for (size_t i = 0; i < sizeof(kKeys) / sizeof(kKeys[0]); i++) {
        if (ioctl(fd, UI_SET_KEYBIT, kKeys[i]) < 0) {
            fprintf(stderr, "uinput-keyboard: UI_SET_KEYBIT %d: %s\n", kKeys[i],
                    strerror(errno));
            return 1;
        }
    }

    struct uinput_setup setup;
    memset(&setup, 0, sizeof(setup));
    /* The name shows up in dumpsys input, so a stray device is traceable. */
    snprintf(setup.name, sizeof(setup.name), "%s", DEVICE_NAME);
    setup.id.bustype = BUS_VIRTUAL;
    setup.id.vendor = 0x1d6b;
    setup.id.product = 0x0003;
    setup.id.version = 0x0001;
    if (ioctl(fd, UI_DEV_SETUP, &setup) < 0) {
        fprintf(stderr, "uinput-keyboard: UI_DEV_SETUP: %s\n", strerror(errno));
        return 1;
    }
    if (ioctl(fd, UI_DEV_CREATE) < 0) {
        fprintf(stderr, "uinput-keyboard: UI_DEV_CREATE: %s\n", strerror(errno));
        return 1;
    }

    /* The device only appears in /dev/input once the kernel has read the
     * descriptor, so anyone looking for it needs it to exist first. */
    sleep(1);
    char node[320] = {0};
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
        if (sscanf(line, "%15s", command) != 1) {
            continue;
        }
        if (command[0] == '#') {
            continue;
        }
        if (strcmp(command, "key") == 0) {
            /* "key 41 1" is a press and "key 41 0" is a release. */
            int code = 0;
            int value = 0;
            if (sscanf(line, "%*s %d %d", &code, &value) != 2) {
                fprintf(stderr, "uinput-keyboard: bad command: %s", line);
                continue;
            }
            emit(fd, EV_KEY, code, value);
        } else if (strcmp(command, "type") == 0) {
            /* A press and a release of a named key: what a player does. */
            char name[64] = {0};
            if (sscanf(line, "%*s %63s", name) != 1) {
                fprintf(stderr, "uinput-keyboard: bad command: %s", line);
                continue;
            }
            const int code = code_of(name);
            if (code == 0) {
                fprintf(stderr, "uinput-keyboard: no such key: %s\n", name);
                continue;
            }
            emit(fd, EV_KEY, code, 1);
            emit(fd, EV_SYN, SYN_REPORT, 0);
            usleep(40000);
            emit(fd, EV_KEY, code, 0);
        } else if (strcmp(command, "sleep") == 0) {
            int ms = 0;
            if (sscanf(line, "%*s %d", &ms) != 1) {
                fprintf(stderr, "uinput-keyboard: bad command: %s", line);
                continue;
            }
            usleep((useconds_t)ms * 1000);
            continue;
        } else if (strcmp(command, "quit") == 0) {
            break;
        } else {
            fprintf(stderr, "uinput-keyboard: bad command: %s", line);
            continue;
        }
        emit(fd, EV_SYN, SYN_REPORT, 0);
        fflush(stdout);
    }

    ioctl(fd, UI_DEV_DESTROY);
    close(fd);
    return 0;
}

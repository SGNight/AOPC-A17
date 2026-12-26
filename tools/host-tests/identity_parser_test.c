/*
 * identity_parser_test.c -- the port's identity table, parsed on the host.
 *
 * WHY THIS EXISTS.  An armed process answers its property reads from the
 * port's table, and the table is parsed by bionic's own reader
 * (android_17/bionic/libc/system_properties/aopc_identity.cpp).  The reader's
 * edge cases are the ones that decide whether the port is detected:
 *
 *   - an entry whose name or value does not fit is SKIPPED, so that property
 *     falls back to the port's own value -- which is a leak;
 *   - a table that does not fit is CUT, so the entries after the cut are not
 *     applied -- also a leak;
 *   - a read that fails half way leaves a file that LOOKS complete.
 *
 * A device cannot produce those on demand: the port's own table is 9 KB and
 * its list is 1 KB, so the cut and the skip never happen there, and the
 * instrument on the device measures the RESULT and not the PARSER.  So the
 * reader is compiled for the host, against a fixture, and driven here.
 *
 * WHAT IT DRIVES.  The tree's own file, unmodified: the reader is compiled
 * with the identity directory and the guest's CPU file pointed at the
 * fixture (both are compile-time constants in the reader for exactly this
 * reason).
 *
 * The warnings are part of the contract: a table that is applied in part must
 * say so, because a table that looks complete while one property still reads
 * the port's own value is the failure this whole thing exists to prevent.
 */
#include <stdarg.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "private/aopc_identity.h"
#include "system_properties/prop_info.h"

/* ---------------------------------------------------------------- the log */

/* Every line the reader logs, so the test can ask whether a warning was said. */
#define MAX_LOG_LINES 64
static char gLog[MAX_LOG_LINES][256];
static int gLogCount;

int async_safe_format_log(int priority, const char* tag, const char* fmt, ...) {
    (void)priority;
    (void)tag;
    va_list ap;
    va_start(ap, fmt);
    if (gLogCount < MAX_LOG_LINES) {
        vsnprintf(gLog[gLogCount], sizeof(gLog[0]), fmt, ap);
        gLogCount++;
    }
    va_end(ap);
    return 0;
}

static bool logged(const char* needle) {
    for (int i = 0; i < gLogCount; i++) {
        if (strstr(gLog[i], needle) != NULL) return true;
    }
    return false;
}

/* ---------------------------------------------------------------- the checks */

static int gFailures;

#define CHECK(what, cond)                                                     \
    do {                                                                      \
        if (cond) {                                                           \
            printf("ok   %s\n", (what));                                      \
        } else {                                                              \
            printf("FAIL %s   (%s:%d)\n", (what), __FILE__, __LINE__);        \
            gFailures++;                                                      \
        }                                                                     \
    } while (0)

/* ---------------------------------------------------------------- the fixture */

static const char* kDir = AOPC_IDENTITY_DIR;

static void write_file(const char* name, const char* content) {
    char path[512];
    snprintf(path, sizeof(path), "%s/%s", kDir, name);
    FILE* f = fopen(path, "w");
    if (f == NULL) {
        fprintf(stderr, "cannot write %s\n", path);
        exit(2);
    }
    fputs(content, f);
    fclose(f);
}

static void write_bytes(const char* name, const char* content, size_t length) {
    char path[512];
    snprintf(path, sizeof(path), "%s/%s", kDir, name);
    FILE* f = fopen(path, "w");
    if (f == NULL) {
        fprintf(stderr, "cannot write %s\n", path);
        exit(2);
    }
    fwrite(content, 1, length, f);
    fclose(f);
}

static void move_file(const char* name, const char* to) {
    char path[512];
    snprintf(path, sizeof(path), "%s/%s", kDir, name);
    if (rename(path, to) != 0) {
        fprintf(stderr, "cannot move %s\n", path);
        exit(2);
    }
}

static void move_back(const char* to, const char* name) {
    char path[512];
    snprintf(path, sizeof(path), "%s/%s", kDir, name);
    if (rename(to, path) != 0) {
        fprintf(stderr, "cannot move %s back\n", to);
        exit(2);
    }
}

/* The guest's CPU file: eight processors, the tablet's count. */
static void write_cpuinfo(void) {
    char text[2048];
    size_t at = 0;
    for (int i = 0; i < 8; i++) {
        at += snprintf(text + at, sizeof(text) - at,
                       "processor\t: %d\nBogoMIPS\t: 38.40\n\n", i);
    }
    write_bytes("cpuinfo.arm64.txt", text, at);
}

/* ---------------------------------------------------------------- the cases */

static const char* kGoodTable =
    "# a comment\n"
    "ro.product.model=SM-X910\n"
    "ro.build.fingerprint=samsung/SM-X910/SM-X910:17/CP2A.260605.016/b3f1a92c07:user/release-keys\n"
    "absent.ro.build.uuid\n"
    "absent.ro.boot.vulkan_hal\n";

static const char* kGoodList =
    "# the packages\n"
    "com.example.game\n"
    "com.other.app\n";

/* The enumeration: what the reader hands out. */
static int gEnumerated;
static char gNames[64][96];

static void count_prop(const prop_info* pi, void* cookie) {
    (void)cookie;
    if (gEnumerated < 64) snprintf(gNames[gEnumerated], sizeof(gNames[0]), "%s", pi->name);
    gEnumerated++;
}

static void case_the_table_is_read(void) {
    printf("-- the table is read, and the armed app answers from it\n");
    write_file("identity.env", kGoodTable);
    write_file("identity.apps", kGoodList);
    write_cpuinfo();
    aopc_identity_refresh();

    aopc_identity_arm("com.example.game", 0);
    CHECK("the listed package is armed", aopc_identity_armed());

    const char* model = aopc_identity_lookup("ro.product.model");
    CHECK("the table's value is the answer", model != NULL && strcmp(model, "SM-X910") == 0);

    const char* fingerprint = aopc_identity_lookup("ro.build.fingerprint");
    CHECK("a long value is the answer too",
          fingerprint != NULL && strncmp(fingerprint, "samsung/SM-X910", 15) == 0);

    CHECK("a property the table declares absent is not there",
          aopc_identity_lookup("ro.build.uuid") == NULL);
    CHECK("and it is said to be absent", aopc_identity_absent("ro.build.uuid"));
    CHECK("a property the table says nothing about is not absent",
          !aopc_identity_absent("ro.nothing.here"));
    CHECK("and it has no value", aopc_identity_lookup("ro.nothing.here") == NULL);

    bool absent = false;
    const IdentityDescriptor* d = aopc_identity_descriptor("ro.product.model", &absent);
    CHECK("the descriptor is the table's own", d != NULL);
    CHECK("and it is not absent", !absent);
    CHECK("and its value is the table's",
          d != NULL && strcmp(d->value, "SM-X910") == 0);
    CHECK("and its name is the table's",
          d != NULL && strcmp(d->name, "ro.product.model") == 0);

    absent = false;
    d = aopc_identity_descriptor("ro.build.uuid", &absent);
    CHECK("an absent property has no descriptor", d == NULL);
    CHECK("and it is said to be absent", absent);

    gEnumerated = 0;
    aopc_identity_foreach(count_prop, NULL);
    CHECK("the enumeration holds the table's names", gEnumerated == 2);
    CHECK("and the absent one is not in it",
          gEnumerated == 2 && strcmp(gNames[0], "ro.product.model") == 0 &&
                  strcmp(gNames[1], "ro.build.fingerprint") == 0);

    CHECK("the cores are the guest's", aopc_identity_cores() == 8);

    CHECK("the CPU file is the port's own",
          aopc_identity_cpuinfo_path("/proc/cpuinfo") != NULL &&
                  strcmp(aopc_identity_cpuinfo_path("/proc/cpuinfo"),
                         AOPC_GUEST_CPU_PATH) == 0);
    CHECK("and no other file is", aopc_identity_cpuinfo_path("/etc/passwd") == NULL);

    aopc_identity_arm("com.not.listed", 0);
    CHECK("a package that is not listed is not armed", !aopc_identity_armed());
    CHECK("and it reads no value at all", aopc_identity_lookup("ro.product.model") == NULL);

    aopc_identity_arm("com.example.game:remote", 0);
    CHECK("a secondary process is armed with its package", aopc_identity_armed());
}

/*
 * A PATTERN: a name with a '*' in it covers every value of it.
 *
 * The blindfold's property names carry the uid of the app they belong to, and
 * the uid moves when the app is reinstalled, so the table declares the SHAPE
 * of the name and not the uids it has had.
 */
static const char* kPatternTable =
    "# a comment\n"
    "ro.product.model=SM-X910\n"
    "absent.persist.aopc.input.*.hide_input\n";

static void case_a_pattern_covers_every_value_of_it(void) {
    printf("-- a pattern hides the name for every uid\n");
    write_file("identity.env", kPatternTable);
    write_file("identity.apps", kGoodList);
    write_cpuinfo();
    aopc_identity_refresh();
    aopc_identity_arm("com.example.game", 0);

    CHECK("the name the pattern covers is absent",
          aopc_identity_absent("persist.aopc.input.10131.hide_input"));
    CHECK("and the name for another uid too",
          aopc_identity_absent("persist.aopc.input.10999.hide_input"));
    CHECK("a name with another prefix is not",
          !aopc_identity_absent("persist.aopc.emulator.10131.hide_input"));
    CHECK("a name with another suffix is not",
          !aopc_identity_absent("persist.aopc.input.10131.hide"));
    CHECK("and the covered name has no value",
          aopc_identity_lookup("persist.aopc.input.10131.hide_input") == NULL);

    bool absent = false;
    const IdentityDescriptor* d =
        aopc_identity_descriptor("persist.aopc.input.10131.hide_input", &absent);
    CHECK("a name the pattern covers has no descriptor", d == NULL);
    CHECK("and it is said to be absent", absent);

    gEnumerated = 0;
    aopc_identity_foreach(count_prop, NULL);
    CHECK("the pattern itself is not enumerated",
          gEnumerated == 1 && strcmp(gNames[0], "ro.product.model") == 0);
}

static void case_the_entries_that_do_not_fit(void) {
    printf("-- an entry that does not fit is skipped, and it is said out loud\n");

    char table[4096];
    size_t at = 0;
    at += snprintf(table + at, sizeof(table) - at, "ro.product.model=SM-X910\n");
    /* A value of 92 characters: the slot holds 91 and the terminator. */
    at += snprintf(table + at, sizeof(table) - at, "ro.too.long=");
    for (size_t i = 0; i < 92; i++) table[at++] = 'x';
    table[at++] = '\n';
    /* A name of 40 characters: it fits the table, but not a property name. */
    at += snprintf(table + at, sizeof(table) - at, "ro.%039d=1\n", 1);
    /* A name of 97 characters: it does not fit the table either. */
    at += snprintf(table + at, sizeof(table) - at, "ro.%096d=1\n", 2);
    write_file("identity.env", table);
    write_file("identity.apps", kGoodList);
    aopc_identity_refresh();
    aopc_identity_arm("com.example.game", 0);

    CHECK("the value that does not fit is skipped", aopc_identity_lookup("ro.too.long") == NULL);
    CHECK("the name that does not fit the table is skipped",
          aopc_identity_lookup("ro.0000000000000000000000000000000000000001") == NULL);
    CHECK("the other entries are still applied",
          aopc_identity_lookup("ro.product.model") != NULL);

    bool absent = false;
    const IdentityDescriptor* d = aopc_identity_descriptor("ro.0000000000000000000000000000000000000001",
                                                           &absent);
    CHECK("a name that fits the table but not a property name has no descriptor", d == NULL);

    CHECK("the skipped entry was said out loud",
          logged("an identity entry does not fit and was skipped"));
    CHECK("and so was the name that does not fit a property name",
          logged("an identity name does not fit a property name"));
}

static void case_the_table_that_does_not_fit(void) {
    printf("-- a table that does not fit is cut, and it is said out loud\n");

    /* 300 KB of table: the first entry is good, the rest is filler whose
     * values do not fit (so the entries are skipped, not applied), and the
     * last entry is past the cut. */
    size_t length = 0;
    char* table = static_cast<char*>(malloc(320 * 1024));
    if (table == NULL) exit(2);
    length += snprintf(table + length, 320 * 1024 - length, "ro.product.model=SM-X910\n");
    for (int i = 0; i < 60; i++) {
        length += snprintf(table + length, 320 * 1024 - length, "ro.filler.%d=", i);
        for (int c = 0; c < 5000; c++) table[length++] = 'x';
        table[length++] = '\n';
    }
    length += snprintf(table + length, 320 * 1024 - length, "ro.after.the.cut=1\n");
    write_bytes("identity.env", table, length);
    free(table);
    write_file("identity.apps", kGoodList);
    aopc_identity_refresh();
    aopc_identity_arm("com.example.game", 0);

    CHECK("the entry before the cut is applied", aopc_identity_lookup("ro.product.model") != NULL);
    CHECK("the entry after the cut is not", aopc_identity_lookup("ro.after.the.cut") == NULL);
    CHECK("the cut was said out loud", logged("the identity table does not fit and was cut"));
}

static void case_the_list_that_does_not_fit(void) {
    printf("-- a list that does not fit is cut, and it is said out loud\n");

    size_t length = 0;
    char* list = static_cast<char*>(malloc(32 * 1024));
    if (list == NULL) exit(2);
    length += snprintf(list + length, 32 * 1024 - length, "com.example.game\n");
    for (int i = 0; i < 2000; i++) {
        length += snprintf(list + length, 32 * 1024 - length, "com.filler.package.number.%d\n", i);
    }
    length += snprintf(list + length, 32 * 1024 - length, "com.after.the.cut\n");
    write_bytes("identity.apps", list, length);
    free(list);
    write_file("identity.env", kGoodTable);
    aopc_identity_refresh();

    aopc_identity_arm("com.example.game", 0);
    CHECK("the package before the cut is armed", aopc_identity_armed());
    aopc_identity_arm("com.after.the.cut", 0);
    CHECK("the package after the cut is not", !aopc_identity_armed());
    CHECK("the cut was said out loud", logged("the app list does not fit and was cut"));
}

static void case_the_files_that_cannot_be_read(void) {
    printf("-- a file that cannot be read is an empty one, and it is said out loud\n");

    write_file("identity.env", kGoodTable);
    write_file("identity.apps", kGoodList);
    move_file("identity.env", "/tmp/aopc-identity-env.away");
    aopc_identity_refresh();
    aopc_identity_arm("com.example.game", 0);
    CHECK("an unreadable table answers nothing", aopc_identity_lookup("ro.product.model") == NULL);
    CHECK("and it was said out loud", logged("the identity table cannot be read"));
    move_back("/tmp/aopc-identity-env.away", "identity.env");

    move_file("identity.apps", "/tmp/aopc-identity-apps.away");
    aopc_identity_refresh();
    aopc_identity_arm("com.example.game", 0);
    CHECK("an unreadable list arms nobody", !aopc_identity_armed());
    CHECK("and it was said out loud", logged("the app list cannot be read"));
    move_back("/tmp/aopc-identity-apps.away", "identity.apps");
}

/*
 * The UID DOOR.
 *
 * The packers that ship with the games rename the process -- the thread name
 * and argv[0] -- about 0.12 s into its life, so a name-keyed arming is one
 * prctl() away from being walked out of.  The uid cannot be changed by the
 * process that owns it: it is assigned at install time.
 *
 * So the reader takes a second list, the uids of the packages on the list,
 * and a process whose uid is on it carries the identity whether its name is
 * the package's name or not.
 */
static void case_the_uid_arms_the_process(void) {
    printf("-- the uid arms the process, and the name is only the first door\n");
    write_file("identity.env", kGoodTable);
    write_file("identity.apps", kGoodList);
    write_file("identity.uids",
               "# the uids of the packages on the list\n"
               "10131 com.example.game\n"
               "10132 com.other.app\n");
    write_cpuinfo();
    aopc_identity_refresh();

    aopc_identity_arm("com.android.nfc", 10131);
    CHECK("a renamed process is armed by its uid", aopc_identity_armed());
    CHECK("and it says which door armed it", aopc_identity_arm_source() == 2);

    aopc_identity_arm("com.example.game", 10131);
    CHECK("a process that is armed by both is armed", aopc_identity_armed());
    CHECK("and it says so", aopc_identity_arm_source() == 3);

    aopc_identity_arm("com.not.listed", 10131);
    CHECK("the uid arms it whatever its name is", aopc_identity_armed());

    aopc_identity_arm("com.not.listed", 99999);
    CHECK("a uid that is not on the list is not armed", !aopc_identity_armed());
    CHECK("and it says so", aopc_identity_arm_source() == 0);

    aopc_identity_arm("com.not.listed", 0);
    CHECK("root is never armed", !aopc_identity_armed());

    CHECK("the table's entries are counted", aopc_identity_table_entries() == 4);
    CHECK("and the absent ones are counted too", aopc_identity_table_absent() == 2);
    CHECK("and the table has a digest", aopc_identity_table_digest() != 0);
}

int main(void) {
    case_the_table_is_read();
    case_a_pattern_covers_every_value_of_it();
    case_the_entries_that_do_not_fit();
    case_the_table_that_does_not_fit();
    case_the_list_that_does_not_fit();
    case_the_files_that_cannot_be_read();
    case_the_uid_arms_the_process();

    printf("\n%s\n", gFailures == 0 ? "OK: the identity table parses the way the port needs it"
                                     : "FAILED");
    return gFailures == 0 ? 0 : 1;
}

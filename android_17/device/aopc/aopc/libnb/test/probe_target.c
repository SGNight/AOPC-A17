/*
 * A module for the patch-engine test to patch.
 *
 * The engine's build table names addresses inside the Intel blob, which
 * cannot be loaded on the host (it wants bionic), so the test patches THIS
 * module instead: it is a real shared object, loaded the real way, with
 * real program headers and real page protections.
 *
 * The bytes are exported so the test can find them with dlsym() and turn
 * the address into the vaddr the engine expects.
 *
 * The probe and its neighbours are const, so they land in .rodata and their
 * page is mapped r-x.  That is deliberate: the engine has to make the page
 * writable before it can write the byte, and put the write permission back
 * afterwards.  A writable probe would skip that whole path and the test
 * would prove nothing about the mprotect().
 *
 * The last byte is NOT const: it lands in .data, which is mapped rw-.  It is
 * the guard against the bug the reference implementation has -- mprotect()ing
 * a hard-coded range that covers .text and .data, then putting it back to
 * r-x, strips the write permission from .data and the translator faults on
 * its first global write.  The engine only ever touches the ONE page that
 * holds the byte it is patching, so this byte's page must still be writable
 * after the patch.
 */
const unsigned char nb_test_probe = 0x01;      /* the byte the test patches */
/* The string the test rewrites: seven characters, like the donor's own
 * "houdini" -> "aopccpu", and the same length in both, so nothing behind
 * it in .rodata moves. */
const char nb_test_string[] = "houdini";
const unsigned char nb_test_neighbour = 0x02;  /* must not be touched */
const unsigned char nb_test_other = 0x03;      /* must not be touched */
/* A body the trampoline test replaces: thirteen bytes of the translator's
 * own syscall body, which the engine overwrites with a jump. */
const unsigned char nb_test_body[16] = {
    0x50, 0x48, 0x89, 0xf8, 0x48, 0x89, 0xf7, 0x48,
    0x89, 0xd6, 0x0f, 0x05, 0x59, 0xc3, 0x90, 0x90,
};
unsigned char nb_test_data = 0x04;             /* must stay writable */

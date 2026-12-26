/*
 * A stand-in for Mesa's blake3, for the host probe.
 *
 * The probe links Mesa's drirc parser, and the parser hashes a shader's bytes when a
 * <shader> element carries a blake3 attribute. The app never writes a <shader> element,
 * so that path is not what the probe is here to test, and the real blake3 -- five
 * hand-written assembly variants and their dispatch -- is a lot of build for a path the
 * test never takes.
 *
 * What matters is that the stand-in behaves like the real one at the point the parser
 * looks: the hex is turned into the same bytes, so a <shader blake3="..."> attribute is
 * compared against the same value and the same applications are ignored.
 *
 * The option parsing -- the whole point of the probe -- is Mesa's own code, untouched.
 */

#include <string.h>

#include "util/mesa-blake3.h"

static int
hex_value(char c)
{
   if (c >= '0' && c <= '9') {
      return c - '0';
   }
   if (c >= 'a' && c <= 'f') {
      return c - 'a' + 10;
   }
   if (c >= 'A' && c <= 'F') {
      return c - 'A' + 10;
   }
   return -1;
}

void
_mesa_blake3_hex_to_blake3(unsigned char *buf, const char *hex)
{
   size_t i;

   memset(buf, 0, BLAKE3_OUT_LEN);
   if (hex == NULL) {
      return;
   }
   for (i = 0; i < BLAKE3_OUT_LEN && hex[2 * i] != '\0' && hex[2 * i + 1] != '\0'; i++) {
      const int hi = hex_value(hex[2 * i]);
      const int lo = hex_value(hex[2 * i + 1]);
      if (hi < 0 || lo < 0) {
         return;
      }
      buf[i] = (unsigned char)((hi << 4) | lo);
   }
}

void
_mesa_blake3_format(char *buf, const unsigned char *blake3)
{
   static const char digits[] = "0123456789abcdef";
   size_t i;

   for (i = 0; i < BLAKE3_OUT_LEN; i++) {
      buf[2 * i] = digits[(blake3[i] >> 4) & 0xf];
      buf[2 * i + 1] = digits[blake3[i] & 0xf];
   }
   buf[2 * BLAKE3_OUT_LEN] = '\0';
}

/*
 * The parser hashes a shader's bytes and compares the hash with the one in the
 * attribute. The stand-in only has to do what the comparison needs: the same bytes give
 * the same hash, and different bytes give a different one.
 */
void
_mesa_blake3_compute(const void *data, size_t size, blake3_hash result)
{
   const unsigned char *bytes = data;
   uint64_t hash = 1469598103934665603ULL;
   size_t i;

   memset(result, 0, BLAKE3_OUT_LEN);
   for (i = 0; i < size; i++) {
      hash = (hash ^ bytes[i]) * 1099511628211ULL;
   }
   for (i = 0; i < 8; i++) {
      result[i] = (unsigned char)((hash >> (8 * i)) & 0xff);
   }
}

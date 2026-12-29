
#include "nb_loader.h"

#include <dlfcn.h>

#include <log.h>

namespace libnb {

namespace {

// The host's libc, the one the host's loader knows.
constexpr const char* kHostLibc = "/apex/com.android.runtime/lib64/bionic/libc.so";

}  // namespace

void LogHostLoaderState() {
  // Once per process.  The probe is EVIDENCE that the host's loader is
  // intact in a guest process, and the evidence does not get stronger when
  // it is said again: this is called from the bridge's initialize AND from
  // every loadLibrary, and an app that loads two hundred libraries would
  // say the same four lines two hundred times.
  static bool logged = false;
  if (logged) return;
  logged = true;

  void* exit_sym = dlsym(nullptr, "exit");
  info_print("loader probe: dlsym(RTLD_DEFAULT, \"exit\") = %p", exit_sym);

  Dl_info info{};
  if (exit_sym != nullptr && dladdr(exit_sym, &info) != 0 && info.dli_fname != nullptr) {
    info_print("loader probe: dladdr -> %s", info.dli_fname);
  }

  void* h = dlopen(kHostLibc, RTLD_LAZY | RTLD_GLOBAL);
  info_print("loader probe: dlopen(%s) = %p (%s)", kHostLibc, h, h != nullptr ? "ok" : dlerror());
  if (h != nullptr) {
    info_print("loader probe: dlsym(handle, \"dl_iterate_phdr\") = %p",
               dlsym(h, "dl_iterate_phdr"));
  }
}

}  // namespace libnb

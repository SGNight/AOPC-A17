/*
 * The host's loader, seen from inside a guest process.
 *
 * libnb runs in the zygote and in every app process, and in an app process
 * the host's loader is not the host's own any more: the translator has
 * loaded the guest's libraries into the process and the guest's symbols
 * share the host's lookup scope.  This file holds the shim's side of that:
 * the probe that says what the host's loader answers, and the hook that
 * keeps the host's answer the host's.
 */

#ifndef LIBNB_NB_LOADER_H_
#define LIBNB_NB_LOADER_H_

namespace libnb {

// What the host's loader answers in this process.  Called once, at the
// bridge's initialize, which ART calls in the app process.
void LogHostLoaderState();

}  // namespace libnb

#endif  // LIBNB_NB_LOADER_H_

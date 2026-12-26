## What comes with the system

Eight apps are installed for you the first time the system reports that it has booted:

- the **KernelSU manager**, which grants root
- **Material Files**, the file manager
- **Termux**, a terminal
- **Aurora Store**, an anonymous Google Play client
- **F-Droid**, the free-software store
- **LibreTube**, a video client that talks to Piped
- **DuckDuckGo**, the browser, and the system's default browser
- **mpv**, a media player

They are ordinary user apps. You can uninstall any of them, and an uninstall stays until the data partition is wiped.

The **Google Play Store** and **Google Play Services** are in the image too, as system apps. Both are native x86_64 builds, so no translator is involved in them.

## How the preloaded apps are installed and updated

They are not baked into the image as system apps. Each one sits in the image as a data file, and a boot-time script installs it with the system's own installer once the desktop is up. The script keeps a marker for each app holding the checksum of the file it installed.

That marker is what makes updates work:

- A later image carrying a different build of an app no longer matches the checksum, so the script installs the new build over the old one at the next boot.
- An app you uninstalled yourself keeps its marker, and the script leaves it alone.
- A wipe of the data partition clears the markers, so all eight come back.

The apps also update themselves from their own store, and that is deliberate. The port's rule is that a third-party app keeps the signature it was published with. A system-app install repacks and re-signs the archive, which would freeze the app at the version in the image and stop its store from updating it.

## Installing more

- **F-Droid** installs free software from its own repositories, with no Google account.
- **Aurora Store** installs from Google Play without a Google account.
- **The Google Play Store** works with a normal Google account, and Play Services is there to serve it.
- **Sideloading an APK** — copy the `.apk` onto the machine and install it. From a terminal on the port:

```sh
pm install app.apk
```

From the terminal on the port itself, with the file in the shared storage:

```
pm install /storage/emulated/0/Download/app.apk
pm list packages | grep -i appname
pm uninstall com.example.app
```

From another machine, over adb:

```sh
adb install file.apk
```

F-Droid, Aurora Store and Termux have the "install other apps" permission turned on for them, so an install started inside one of them works without a trip to Settings.

## Why two of them cannot be system apps

The KernelSU manager and Material Files cannot be installed as system apps at all, and the reason is the signature rule above.

Their APKs pack their native libraries in compressed form. The build refuses a signed prebuilt whose libraries are compressed, and the system-app path is exactly the path that repacks and re-signs. So the install cannot be done without destroying the signature the app needs in order to update itself.

The KernelSU manager has a second reason, and it is a hard one: the kernel only ever recognises a manager installed under `/data/app`. A manager installed as a system app would never be crowned, and it would never grant root.

The Google apps are held to the same rule from the other side. They keep their own signature and are deliberately not re-signed with the platform key, because a re-signed copy is refused by the Play Store.

## One gap worth knowing

The Google apps come from a payload that is not kept in the repository. It is a local download in the build tree, and the tree's whole vendor directory is ignored by version control, so if that payload is deleted it cannot be fetched again. It is in the image you are running; it is not safe to throw away.

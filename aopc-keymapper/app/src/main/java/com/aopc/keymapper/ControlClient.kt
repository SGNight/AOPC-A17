package com.aopc.keymapper

import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.SystemProperties

import java.io.DataInputStream
import java.io.IOException
import java.nio.charset.StandardCharsets

/**
 * The client for the port's control socket.
 *
 * <p>The daemon owns the two things only root can change: the runtime Mesa drirc and the
 * device's ro.* properties. The app cannot write them itself -- the port's policy gives
 * appdomain read on /data/aopc and nothing more -- so it asks the daemon.
 *
 * <p>Nothing here throws when the daemon is not running. A missing daemon means the app
 * cannot change those two things, and that is a message on a screen, not a crash.
 *
 * <p>The socket is {@link LocalSocket}, not {@code java.net.Socket}: Android's
 * {@code java.net.Socket} has no unix-domain constructor -- {@code Socket(String)} is the
 * TCP host constructor -- so the daemon's socket cannot be reached through it at all.
 * {@code LocalSocket} is the framework's own unix domain socket and it is what the daemon
 * is a plain {@code AF_UNIX} peer of.
 *
 * <p>The wire format is the daemon's ({@code aopc_control.c}): a request is a verb line, a
 * length line and the body; a reply is {@code OK}, a length line and the body -- or
 * {@code ERR <reason>} and nothing else. The length line is always there, even for an
 * empty body, so the reader never has to guess.
 *
 * <p><b>Every request travels on a connection of its own.</b> The daemon answers one
 * request per connection and then closes it, so a second request on the same socket finds
 * a closed peer and its reply never comes. It is also single-threaded: it blocks in
 * read_line until the request arrives, so a connection left open without a request on it
 * holds up every other caller. A client here therefore opens a connection, makes exactly
 * one request on it and closes it, and holds no state between requests.
 */
internal class ControlClient private constructor() {

    companion object {

        /** Where the daemon listens. */
        private const val SOCKET = "/data/aopc/control.sock"

        /** The longest reply line the client reads. */
        private const val MAX_LINE = 4096

        /**
         * How long a request may take before the caller gives up on it.
         *
         * <p>The daemon is a single thread that answers one request per connection, its
         * socket is open to every app on the device, and its listen backlog is eight. A
         * daemon that is wedged, or eight connections that never send anything, must not
         * take the app's own thread with it.
         *
         * <p>The daemon answers in milliseconds, so this is a deadline and not a wait: it
         * is the time the caller gives up rather than the time it expects to spend.
         */
        private const val TIMEOUT_MS = 2000L

        /**
         * The deadline for a request that erases a games data.
         *
         * <p>Erasing a games data is deleting what it downloaded, and that is
         * minutes, not milliseconds. The daemon waits for the erase to finish, so
         * the client waits with it.
         */
        private const val CLEAR_TIMEOUT_MS = 600_000L

        /**
         * init's control property that stops a service and starts it again.
         *
         * <p>This is init's own interface, and it is the only way a service is restarted:
         * `init` owns the services, and a property is how it is told.
         */
        private const val CTL_RESTART = "ctl.restart"

        /**
         * The init service that runs the port's control daemon.
         *
         * <p>The name is init's, from the port's `init.aopc.rc`: the service is
         * `aopc-control` and the binary it runs is `aopc_control`.
         */
        private const val CONTROL_SERVICE = "aopc-control"

        /**
         * Asks init to restart the port's control daemon.
         *
         * <p>The daemon is the port's privileged half: it writes the runtime drirc and the
         * device's properties, and the app can do neither. A daemon that is not answering is
         * therefore not something the player can wait out, and it is not something the app
         * can fix on its own -- but init can, and init is told over `ctl.restart`.
         *
         * <p>init checks the caller's SELinux context before it acts on a `ctl.` property
         * (`CheckControlPropertyPerms` in `system/core/init/property_service.cpp`), and this
         * port boots SELinux permissive, so the check passes and init acts. That is the
         * port's own arrangement and the reason this works: an enforcing port would need a
         * rule of its own, and the rule would be about this one service rather than about
         * every service on the device.
         *
         * <p>The write is an IPC to init and it can block, so it is made on a worker thread
         * with the same deadline the socket requests have: the caller's thread is the UI
         * thread at every call site, and a UI thread that waits forever is an app that
         * cannot be used.
         *
         * @return true when init took the request.
         */
        internal fun restartDaemon(): Boolean {
            var taken = false
            val worker = Thread({
                try {
                    SystemProperties.set(CTL_RESTART, CONTROL_SERVICE)
                    taken = true
                } catch (e: RuntimeException) {
                    // init said no. It has already logged why, and there is no API that
                    // asks for more detail than the message.
                    taken = false
                }
            }, "daemon-restart")
            // A worker that outlives its deadline must not keep the process alive: it
            // is the caller's deadline that ends the wait, and the worker is only
            // allowed to be late. The socket's own worker says the same.
            worker.isDaemon = true
            worker.start()
            worker.join(TIMEOUT_MS)
            return taken && !worker.isAlive
        }

        /**
         * Whether the daemon is there and answering.
         *
         * <p>A daemon that refuses this app's uid answers nothing, so this is false for
         * "not running" and for "running but the uid map does not name this app" alike.
         * Both are things the user is told about on the screen.
         */
        internal fun daemonUp(): Boolean {
            return request("PING", null) != null
        }

        /**
         * Writes a file through the daemon.
         *
         * @param path the file to write; it must be inside /data/aopc or the person's own
         *        drirc directory.
         * @param body the file's bytes.
         * @return true when the daemon wrote it.
         */
        internal fun write(path: String, body: ByteArray): Boolean {
            return request("WRITE " + path, body) != null
        }

        /**
         * Reads a file through the daemon.
         *
         * <p>The app cannot read the emulated storage itself: the mount is closed to an app
         * without a storage permission, and this one has none. The daemon runs as root and
         * can.
         *
         * @param path the file to read; it must be inside /data/aopc or the person's own
         *        drirc directory.
         * @return the file's bytes, or null when the daemon refused or the file is not there.
         */
        internal fun read(path: String): ByteArray? {
            return request("READ " + path, null)
        }

        /**
         * Closes a package: the daemon force-stops it.
         *
         * <p>The app cannot do this for itself: killing another app's background
         * processes is best effort -- it does not touch a process that holds a
         * service, and it does not put the package in the stopped state, so a
         * service of the game could come back and race the launch. The daemon is
         * root.
         *
         * <p>The identity is delivered where the process is created, so a game that
         * is already running is a game that was forked before the decision was made.
         * It has to be closed and started again, and this is the close.
         *
         * @param pkg the package to close.
         * @return true when the daemon closed it.
         */
        internal fun close(pkg: String): Boolean {
            return request("CLOSE " + pkg, null) != null
        }

        /**
         * Erases a packages data: the daemon runs pm clear as root.
         *
         * <p>The app cannot do this for itself: CLEAR_APP_USER_DATA is
         * signature|installer, and the installer of an app that came from a
         * store is the store, so this app does not hold it. The daemon is root.
         *
         * @return true when the data is gone.
         */
        internal fun clear(pkg: String): Boolean {
            return request("CLEAR " + pkg, null, CLEAR_TIMEOUT_MS) != null
        }

        /**
         * Applies an identity table: the daemon installs it and keeps the port's own
         * hygiene whole.
         *
         * <p>The app writes the table into its own files directory and points the
         * daemon at that file: the daemon reads it as root, merges the image's own
         * "absent." entries into it and installs it 0600. The app cannot write the
         * port's own table -- the daemon refuses that -- and it does not try to.
         *
         * @param path the file to apply; it must be inside the app's own files
         *        directory, and the daemon refuses anything else.
         * @return what the daemon said: the outcome, and the reason when it
         *         refused.
         */
        internal fun apply(path: String): ControlReply {
            return requestReply("APPLY " + path, null)
        }

        /**
         * Puts the port's own table back.
         *
         * <p>The image's table goes over the live one, the copy the daemon kept for
         * the boot is removed, and the guest's cpuinfo is the port's own again.
         *
         * @return what the daemon said: the outcome, and the reason when it refused.
         */
        internal fun revert(): ControlReply {
            return requestReply("REVERT", null)
        }

        /**
         * The names of the .conf files in the person's own drirc directory.
         *
         * <p>Only ".conf" files are listed, because that is what Mesa reads. The names come
         * back sorted, which is the order Mesa parses them in, so the app's own merge of the
         * files is the merge Mesa makes.
         *
         * @return the names, one per line, or null when the daemon refused.
         */
        internal fun list(dir: String): String? {
            val body = request("LIST " + dir, null)
            if (body == null) {
                return null
            }
            return String(body, StandardCharsets.UTF_8)
        }

        /**
         * One request, and the daemon's own answer.
         *
         * <p>The plain request() throws the reason away: it answers with the body or
         * with null, and a page that has to say why the daemon refused needs the
         * reason. So this one keeps it.
         *
         * <p>The exchange runs on a worker thread with a deadline, exactly as the
         * other requests do: the daemon is a single thread that answers one request
         * per connection, and a caller that waits forever is a frozen screen.
         *
         * @return the outcome, and the reason when the daemon refused.
         */
        private fun requestReply(header: String, body: ByteArray?): ControlReply {
            var reply: ControlReply? = null
            val socket = LocalSocket()
            val worker = Thread({
                try {
                    socket.connect(
                        LocalSocketAddress(SOCKET, LocalSocketAddress.Namespace.FILESYSTEM),
                    )
                    socket.soTimeout = TIMEOUT_MS.toInt()
                    reply = exchangeReply(socket, header, body)
                } catch (e: IOException) {
                    reply = ControlReply(false, "")
                } finally {
                    closeQuietly(socket)
                }
            }, "control-client")
            worker.isDaemon = true
            worker.start()
            worker.join(TIMEOUT_MS)
            if (worker.isAlive) {
                // The daemon is wedged, or its backlog is full: the answer is not
                // coming and the caller must not wait for it.
                closeQuietly(socket)
                return ControlReply(false, "")
            }
            return reply ?: ControlReply(false, "")
        }

        /** The exchange itself, on a connection that is already open. */
        private fun exchangeReply(
            socket: LocalSocket,
            header: String,
            body: ByteArray?,
        ): ControlReply {
            val input = DataInputStream(socket.inputStream)
            val out = socket.outputStream
            val payload = body ?: ByteArray(0)
            out.write(ControlWire.request(header, payload))
            out.flush()
            val status = readLine(input)
            if (status == null) {
                return ControlReply(false, "")
            }
            if (!ControlWire.isOk(status)) {
                return ControlReply(false, ControlWire.reason(status))
            }
            val n = ControlWire.bodyLength(readLine(input))
            if (n < 0) {
                return ControlReply(false, "")
            }
            val reply = ByteArray(n)
            input.readFully(reply)
            // The daemon's body ends with a newline; the page shows the body as it
            // is, and a trailing newline in a message is noise.
            return ControlReply(true, String(reply, StandardCharsets.UTF_8).trimEnd('\n'))
        }

        /**
         * Sends one request and reads the reply.
         *
         * <p>The exchange runs on a worker thread and the caller waits for it with a
         * deadline, so a daemon that never answers cannot take the caller's thread with
         * it. The caller's thread is the UI thread at most of the call sites, and a UI
         * thread that waits forever is an app that cannot be used.
         *
         * <p>The whole exchange is on the worker and not only the reply: the connect is
         * the other place that waits, because the daemon's backlog is eight and a ninth
         * connection waits for room. There is no timeout on `connect` on this tree --
         * the overload that takes one throws `UnsupportedOperationException` -- so the
         * worker's deadline is what covers it.
         *
         * @return the reply's body, or null when the daemon refused, is gone, or did not
         *         answer in time.
         */
        private fun request(header: String, body: ByteArray?): ByteArray? {
            return request(header, body, TIMEOUT_MS)
        }

        /**
         * One request, with the callers own deadline.
         *
         * <p>The deadline is on the socket and on the join, so a daemon that does
         * not answer costs the caller the wait and not more.
         */
        private fun request(header: String, body: ByteArray?, timeoutMs: Long): ByteArray? {
            var reply: ByteArray? = null
            // The socket is made here and not in the worker: a connect that never returns
            // leaves the worker blocked inside it, and the caller is the one who has to be
            // able to close the socket to let it go.
            val socket = LocalSocket()
            val worker = Thread({
                try {
                    // The daemon binds a filesystem path, so the address is in the
                    // filesystem namespace -- not the abstract one, which has no path at
                    // all.
                    socket.connect(
                        LocalSocketAddress(SOCKET, LocalSocketAddress.Namespace.FILESYSTEM),
                    )
                    // The read is the part that waits for the daemon, and it waits with a
                    // deadline of its own so the worker finishes on its own.
                    socket.soTimeout = timeoutMs.toInt()
                    reply = exchange(socket, header, body)
                } catch (e: IOException) {
                    reply = null
                } finally {
                    closeQuietly(socket)
                }
            }, "control-client")
            // A worker that outlives its deadline must not keep the process alive: it is
            // the caller's deadline that ends the wait, and the worker is only allowed to
            // be late.
            worker.isDaemon = true
            worker.start()
            worker.join(timeoutMs)
            if (worker.isAlive) {
                // The daemon is wedged, or its backlog is full and the connection was
                // never accepted. The answer is not coming and the caller must not wait
                // for it: a socket that does not answer is a message on a screen, not a
                // frozen screen.
                //
                // The socket is closed from here, so the worker that is still inside
                // connect() gets the error and comes back. A request that times out
                // leaves a thread behind otherwise, and the next one leaves another.
                closeQuietly(socket)
                return null
            }
            return reply
        }

        /** The exchange itself, on a connection that is already open. */
        private fun exchange(socket: LocalSocket, header: String, body: ByteArray?): ByteArray? {
            val input = DataInputStream(socket.inputStream)
            val out = socket.outputStream
            val payload = body ?: ByteArray(0)
            out.write(ControlWire.request(header, payload))
            out.flush()
            val status = readLine(input)
            if (!ControlWire.isOk(status)) {
                return null
            }
            // The length is the daemon's own number, and a daemon that answers with
            // something else has not answered. The number is read by [ControlWire], which
            // is where that can be checked.
            val n = ControlWire.bodyLength(readLine(input))
            if (n < 0) {
                return null
            }
            val reply = ByteArray(n)
            input.readFully(reply)
            return reply
        }

        /** One newline-terminated line, or null at the end of the stream. */
        private fun readLine(input: DataInputStream): String? {
            val sb = StringBuilder()
            while (true) {
                val c = input.read()
                if (c == -1) {
                    break
                }
                if (c == '\n'.code) {
                    return sb.toString()
                }
                sb.append(c.toChar())
                if (sb.length > MAX_LINE) {
                    return null
                }
            }
            return if (sb.length == 0) null else sb.toString()
        }

        /** Closes a socket whose failure nobody can act on. */
        private fun closeQuietly(socket: LocalSocket) {
            try {
                socket.close()
            } catch (e: IOException) {
                // Nothing to do; the socket is being dropped either way.
            }
        }
    }
}

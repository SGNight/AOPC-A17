/*
 * mesa-perf -- how fast does this machine's GL path actually go?
 *
 * The port picks the Mesa renderer at boot (aopc_select_egl.sh) and the choice
 * is global: native GL (iris, radeonsi) or zink, which is GL implemented on
 * top of Vulkan. Which one is faster is a property of the machine, and the
 * answer differs per GPU, so it has to be MEASURED rather than argued.
 *
 * Two workloads, because a driver can win one and lose the other:
 *
 *   geometry  200k small triangles per frame -- vertex and draw-call bound
 *   fill      200 full-screen quads per frame -- fragment bound
 *
 * The rendering target is an FBO with a texture, so the measurement does not
 * depend on a display, a scanout or a window manager. Each frame ends with
 * glFinish() AND a 1x1 glReadPixels(), and the read is what makes the number
 * mean something: glFinish alone can return before the work has drained, and
 * a driver that queues work asynchronously would then be measured on how fast
 * it QUEUES, not on how fast it RENDERS.
 *
 * Build (the NDK is already in the tree for the Mesa build):
 *
 *   TC=out/mesa/ndk/android-ndk-r27c/toolchains/llvm/prebuilt/linux-x86_64
 *   $TC/bin/clang --target=x86_64-linux-android31 --sysroot=$TC/sysroot \
 *       -O2 -o /tmp/mesa-perf tools/mesa-perf.c -lEGL -lGLESv2
 *   adb push /tmp/mesa-perf /data/local/tmp/mesa-perf
 *   adb shell chmod 755 /data/local/tmp/mesa-perf
 *   adb shell /data/local/tmp/mesa-perf
 *
 * The driver that answers is printed first, because a number without the
 * renderer it was measured on is not a measurement.
 *
 * SPDX-License-Identifier: Apache-2.0
 */

#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES2/gl2.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#define W 1920
#define H 1080

static const char *VS =
    "attribute vec4 pos;"
    "void main() { gl_Position = pos; }";

static const char *FS =
    "precision mediump float;"
    "void main() { gl_FragColor = vec4(0.2, 0.4, 0.6, 1.0); }";

static double now_ms(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return ts.tv_sec * 1000.0 + ts.tv_nsec / 1.0e6;
}

static GLuint compile(GLenum type, const char *src)
{
    GLuint s = glCreateShader(type);
    glShaderSource(s, 1, &src, NULL);
    glCompileShader(s);
    GLint ok = 0;
    glGetShaderiv(s, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        char log[2048];
        glGetShaderInfoLog(s, sizeof(log), NULL, log);
        fprintf(stderr, "shader compile failed: %s\n", log);
        exit(1);
    }
    return s;
}

/* One workload: TRIS triangles per frame, or QUADS full-screen quads. */
static double run(const char *label, int tris, int quads, int frames)
{
    GLfloat *verts = malloc((size_t)tris * 6 * sizeof(GLfloat));
    int i;
    /* Small triangles on a grid: each one covers a couple of pixels, so the
     * workload is vertex-bound and measures the driver's vertex path rather
     * than its fill rate. (A random spread of triangles is 100% overdraw and
     * measures the fill path no matter what the label says.) */
    for (i = 0; i < tris; i++) {
        int gx = i % 480, gy = i / 480;
        float x = -1.f + (float)gx * 4.f / (float)W;
        float y = -1.f + (float)gy * 4.f / (float)H;
        float sx = 4.f / (float)W, sy = 4.f / (float)H;
        GLfloat *t = verts + (size_t)i * 6;
        t[0] = x;      t[1] = y;
        t[2] = x + sx; t[3] = y;
        t[4] = x;      t[5] = y + sy;
    }

    /* GLES2 has no client-side vertex arrays, and every workload needs its
     * OWN buffer: a draw that reads the previous workload's buffer measures
     * the wrong thing (and looks like a spectacular win while it does). */
    {
        GLuint vbo = 0;
        glGenBuffers(1, &vbo);
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        if (tris > 0) {
            glBufferData(GL_ARRAY_BUFFER, (size_t)tris * 6 * sizeof(GLfloat), verts, GL_STATIC_DRAW);
        } else {
            static const GLfloat quad[8] = { -1.f, -1.f, 1.f, -1.f, -1.f, 1.f, 1.f, 1.f };
            glBufferData(GL_ARRAY_BUFFER, sizeof(quad), quad, GL_STATIC_DRAW);
        }
        glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, 0, (void *)0);
        glEnableVertexAttribArray(0);
    }
    glClearColor(0.f, 0.f, 0.f, 1.f);
    glViewport(0, 0, W, H);
    glClear(GL_COLOR_BUFFER_BIT);

    /* warm-up: the first frame pays for shader compilation and the driver's
     * own pipeline setup, and a number that includes it measures the cache
     * being cold rather than the driver being fast. */
    for (i = 0; i < 3; i++) {
        glClear(GL_COLOR_BUFFER_BIT);
        for (int q = 0; q < quads; q++) {
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        }
        if (tris > 0)
            glDrawArrays(GL_TRIANGLES, 0, tris * 3);
        glFinish();
    }

    double t0 = now_ms();
    for (i = 0; i < frames; i++) {
        glClear(GL_COLOR_BUFFER_BIT);
        for (int q = 0; q < quads; q++) {
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        }
        if (tris > 0)
            glDrawArrays(GL_TRIANGLES, 0, tris * 3);
        glFinish();
        /* drain: a 1x1 read forces the pipeline to be finished, so the next
         * frame's timer measures rendering and not queuing. */
        GLubyte px[4] = {0, 0, 0, 0};
        glReadPixels(0, 0, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, px);
    }
    double dt = now_ms() - t0;

    free(verts);
    printf("%-10s %7.2f ms/frame   %8.1f fps\n", label, dt / frames,
           frames * 1000.0 / dt);
    return dt / frames;
}

int main(void)
{
    setvbuf(stdout, NULL, _IONBF, 0);
    EGLDisplay dpy = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    EGLint major, minor;
    if (!eglInitialize(dpy, &major, &minor)) {
        fprintf(stderr, "eglInitialize failed: 0x%x\n", eglGetError());
        return 1;
    }
    eglBindAPI(EGL_OPENGL_ES_API);

    EGLint cfg_attr[] = {
        EGL_SURFACE_TYPE, EGL_PBUFFER_BIT,
        EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
        EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8,
        EGL_NONE
    };
    EGLConfig cfg;
    EGLint n = 0;
    if (!eglChooseConfig(dpy, cfg_attr, &cfg, 1, &n) || n < 1) {
        fprintf(stderr, "eglChooseConfig failed: 0x%x\n", eglGetError());
        return 1;
    }

    EGLint pb_attr[] = { EGL_WIDTH, W, EGL_HEIGHT, H, EGL_NONE };
    EGLSurface surf = eglCreatePbufferSurface(dpy, cfg, pb_attr);

    EGLint ctx_attr[] = { EGL_CONTEXT_CLIENT_VERSION, 2, EGL_NONE };
    EGLContext ctx = eglCreateContext(dpy, cfg, EGL_NO_CONTEXT, ctx_attr);
    if (ctx == EGL_NO_CONTEXT) {
        fprintf(stderr, "eglCreateContext failed: 0x%x\n", eglGetError());
        return 1;
    }
    if (!eglMakeCurrent(dpy, surf, surf, ctx)) {
        fprintf(stderr, "eglMakeCurrent failed: 0x%x\n", eglGetError());
        return 1;
    }

    /* Render into an FBO: the measurement must not depend on a display. */
    GLuint tex, fbo;
    glGenTextures(1, &tex);
    glBindTexture(GL_TEXTURE_2D, tex);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, W, H, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
    glGenFramebuffers(1, &fbo);
    glBindFramebuffer(GL_FRAMEBUFFER, fbo);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex, 0);
    if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
        fprintf(stderr, "FBO incomplete\n");
        return 1;
    }

    printf("GL_RENDERER %s\n", (const char *)glGetString(GL_RENDERER));
    printf("GL_VERSION  %s\n", (const char *)glGetString(GL_VERSION));

    GLuint prog = glCreateProgram();
    glAttachShader(prog, compile(GL_VERTEX_SHADER, VS));
    glAttachShader(prog, compile(GL_FRAGMENT_SHADER, FS));
    glBindAttribLocation(prog, 0, "pos");
    glLinkProgram(prog);
    GLint ok = 0;
    glGetProgramiv(prog, GL_LINK_STATUS, &ok);
    if (!ok) {
        fprintf(stderr, "link failed\n");
        return 1;
    }
    glUseProgram(prog);

    /* GLES2 has no client-side vertex arrays: the data must live in a VBO. */
    GLuint vbo = 0;
    glGenBuffers(1, &vbo);
    glBindBuffer(GL_ARRAY_BUFFER, vbo);
    GLfloat quad[8] = { -1.f, -1.f, 1.f, -1.f, -1.f, 1.f, 1.f, 1.f };
    glBufferData(GL_ARRAY_BUFFER, sizeof(quad), quad, GL_STATIC_DRAW);
    glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, 0, (void *)0);
    glEnableVertexAttribArray(0);

    run("geometry", 200000, 0, 60);
    run("fill", 0, 200, 60);

    return 0;
}

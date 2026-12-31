/*
 * codloader libretro core — runs BlackBerry OS 7 .cod applications ("ROMs")
 * by embedding a JVM that hosts the codloader runtime.
 *
 * This file is part of codloader.
 *
 * This program is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by the
 * Free Software Foundation, either version 3 of the License, or (at your
 * option) any later version.
 *
 * This program is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General
 * Public License for more details: <https://www.gnu.org/licenses/>.
 *
 * Architecture: the BlackBerry application runs in real time on the JVM's
 * own threads (codloader's event-dispatch model is asynchronous, like an
 * always-on device). retro_run() samples the presented framebuffer once per
 * host frame and feeds RetroPad input into the device event queue via
 * dev.codloader.libretro.LibretroBridge.
 *
 * System modules (net_rim_cldc.cod etc.) are loaded from
 *   <frontend system directory>/codloader/
 * (overridable with $CODLOADER_LIBDIR) — they fill the same role BIOS files
 * do for other cores and are not distributable.
 */

#include "libretro.h"

#include <jni.h>

#include <dlfcn.h>
#include <glob.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define CORE_NAME    "codloader"
#define CORE_VERSION "0.1.0"

#define FB_WIDTH  640
#define FB_HEIGHT 480
#define FPS        60.0
#define SAMPLE_RATE 44100.0
#define AUDIO_FRAMES_PER_RUN 735   /* 44100 / 60 */

/* Default classpath of the Debian packages; override with
 * $CODLOADER_CLASSPATH for development trees. */
#define DEFAULT_CLASSPATH \
    "/usr/share/codloader/codloader.jar" \
    ":/usr/share/java/asm.jar" \
    ":/usr/share/java/asm-util.jar"

static retro_environment_t        environ_cb;
static retro_video_refresh_t      video_cb;
static retro_audio_sample_t       audio_cb;
static retro_audio_sample_batch_t audio_batch_cb;
static retro_input_poll_t         input_poll_cb;
static retro_input_state_t        input_state_cb;

static JavaVM *jvm;
static JNIEnv *env;            /* attached to the frontend's run thread */
static jclass  bridge_cls;
static jmethodID m_load, m_frame, m_exit_requested,
                 m_nav_move, m_nav_click, m_send_char, m_send_key;

static uint32_t framebuffer[FB_WIDTH * FB_HEIGHT];
static int16_t  silence[AUDIO_FRAMES_PER_RUN * 2];

static bool game_loaded;
static bool load_attempted;     /* the embedded JVM cannot reload content */
static int16_t prev_pad[16];
static int     dpad_held_frames[16];

static void log_err(const char *fmt, ...)
{
    va_list ap;
    va_start(ap, fmt);
    fprintf(stderr, "[codloader-libretro] ");
    vfprintf(stderr, fmt, ap);
    fprintf(stderr, "\n");
    va_end(ap);
}

/* ---- JVM bring-up ------------------------------------------------------ */

static void *open_libjvm(void)
{
    const char *explicit_path = getenv("LIBJVM_PATH");
    if (explicit_path) {
        void *h = dlopen(explicit_path, RTLD_NOW | RTLD_GLOBAL);
        if (h) return h;
        log_err("LIBJVM_PATH=%s: %s", explicit_path, dlerror());
    }

    const char *java_home = getenv("JAVA_HOME");
    if (java_home) {
        char path[1024];
        snprintf(path, sizeof path, "%s/lib/server/libjvm.so", java_home);
        void *h = dlopen(path, RTLD_NOW | RTLD_GLOBAL);
        if (h) return h;
    }

    static const char *patterns[] = {
        "/usr/lib/jvm/default-java/lib/server/libjvm.so",
        "/usr/lib/jvm/java-*-openjdk-*/lib/server/libjvm.so",
        "/usr/lib/jvm/*/lib/server/libjvm.so",
    };
    for (size_t i = 0; i < sizeof patterns / sizeof *patterns; i++) {
        glob_t g;
        if (glob(patterns[i], 0, NULL, &g) == 0) {
            for (size_t j = 0; j < g.gl_pathc; j++) {
                void *h = dlopen(g.gl_pathv[j], RTLD_NOW | RTLD_GLOBAL);
                if (h) { globfree(&g); return h; }
            }
            globfree(&g);
        }
    }
    return NULL;
}

static bool describe_exception(void)
{
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionDescribe(env);
        (*env)->ExceptionClear(env);
        return true;
    }
    return false;
}

static bool start_jvm(void)
{
    if (jvm) return true;

    void *libjvm = open_libjvm();
    if (!libjvm) {
        log_err("could not locate libjvm.so — install a JRE (default-jre) "
                "or set JAVA_HOME / LIBJVM_PATH");
        return false;
    }

    jint (*create_jvm)(JavaVM **, void **, void *) =
        (jint (*)(JavaVM **, void **, void *))dlsym(libjvm, "JNI_CreateJavaVM");
    jint (*get_created)(JavaVM **, jsize, jsize *) =
        (jint (*)(JavaVM **, jsize, jsize *))dlsym(libjvm, "JNI_GetCreatedJavaVMs");
    if (!create_jvm || !get_created) {
        log_err("libjvm.so lacks JNI invocation symbols: %s", dlerror());
        return false;
    }

    /* Another core (or a previous load) may already own a JVM in-process. */
    jsize existing = 0;
    JavaVM *vms[1];
    if (get_created(vms, 1, &existing) == JNI_OK && existing > 0) {
        jvm = vms[0];
        if ((*jvm)->AttachCurrentThread(jvm, (void **)&env, NULL) != JNI_OK) {
            log_err("failed to attach to the existing JVM");
            jvm = NULL;
            return false;
        }
        return true;
    }

    const char *cp = getenv("CODLOADER_CLASSPATH");
    if (!cp) cp = DEFAULT_CLASSPATH;
    char cp_opt[4096];
    snprintf(cp_opt, sizeof cp_opt, "-Djava.class.path=%s", cp);

    JavaVMOption options[] = {
        { .optionString = cp_opt },
        { .optionString = "-Djava.awt.headless=true" },
        { .optionString = "-Dcodloader.headless=true" },
        { .optionString = "-Xmx256m" },
    };
    JavaVMInitArgs args = {
        .version  = JNI_VERSION_1_8,
        .nOptions = sizeof options / sizeof *options,
        .options  = options,
        .ignoreUnrecognized = JNI_TRUE,
    };

    if (create_jvm(&jvm, (void **)&env, &args) != JNI_OK) {
        log_err("JNI_CreateJavaVM failed (classpath: %s)", cp);
        jvm = NULL;
        return false;
    }
    return true;
}

static bool resolve_bridge(void)
{
    if (bridge_cls) return true;

    jclass local = (*env)->FindClass(env, "dev/codloader/libretro/LibretroBridge");
    if (!local) {
        describe_exception();
        log_err("LibretroBridge not on the classpath — is the codloader "
                "package installed? (override with $CODLOADER_CLASSPATH)");
        return false;
    }
    bridge_cls = (*env)->NewGlobalRef(env, local);
    (*env)->DeleteLocalRef(env, local);

    m_load           = (*env)->GetStaticMethodID(env, bridge_cls, "load",
                                                 "(Ljava/lang/String;Ljava/lang/String;)Z");
    m_frame          = (*env)->GetStaticMethodID(env, bridge_cls, "frame", "()[I");
    m_exit_requested = (*env)->GetStaticMethodID(env, bridge_cls, "exitRequested", "()Z");
    m_nav_move       = (*env)->GetStaticMethodID(env, bridge_cls, "navigationMove", "(II)V");
    m_nav_click      = (*env)->GetStaticMethodID(env, bridge_cls, "navigationClick", "(Z)V");
    m_send_char      = (*env)->GetStaticMethodID(env, bridge_cls, "sendChar", "(C)V");
    m_send_key       = (*env)->GetStaticMethodID(env, bridge_cls, "sendKey", "(IZ)V");
    if (!m_load || !m_frame || !m_exit_requested ||
        !m_nav_move || !m_nav_click || !m_send_char || !m_send_key) {
        describe_exception();
        log_err("LibretroBridge is missing expected methods (version mismatch?)");
        return false;
    }
    return true;
}

/* ---- libretro entry points --------------------------------------------- */

void retro_set_environment(retro_environment_t cb)        { environ_cb = cb; }
void retro_set_video_refresh(retro_video_refresh_t cb)    { video_cb = cb; }
void retro_set_audio_sample(retro_audio_sample_t cb)      { audio_cb = cb; }
void retro_set_audio_sample_batch(retro_audio_sample_batch_t cb) { audio_batch_cb = cb; }
void retro_set_input_poll(retro_input_poll_t cb)          { input_poll_cb = cb; }
void retro_set_input_state(retro_input_state_t cb)        { input_state_cb = cb; }

void retro_init(void)   {}
void retro_deinit(void) {}

unsigned retro_api_version(void) { return RETRO_API_VERSION; }

void retro_get_system_info(struct retro_system_info *info)
{
    memset(info, 0, sizeof *info);
    info->library_name     = CORE_NAME;
    info->library_version  = CORE_VERSION;
    info->valid_extensions = "cod|codset";
    info->need_fullpath    = true;   /* the runtime reads sibling modules itself */
    info->block_extract    = true;
}

void retro_get_system_av_info(struct retro_system_av_info *info)
{
    memset(info, 0, sizeof *info);
    info->geometry.base_width   = FB_WIDTH;
    info->geometry.base_height  = FB_HEIGHT;
    info->geometry.max_width    = FB_WIDTH;
    info->geometry.max_height   = FB_HEIGHT;
    info->geometry.aspect_ratio = (float)FB_WIDTH / (float)FB_HEIGHT;
    info->timing.fps            = FPS;
    info->timing.sample_rate    = SAMPLE_RATE;
}

void retro_set_controller_port_device(unsigned port, unsigned device)
{
    (void)port; (void)device;
}

void retro_reset(void)
{
    /* The embedded JVM cannot restart the app; a frontend restart reloads it. */
}

bool retro_load_game(const struct retro_game_info *game)
{
    if (!game || !game->path) return false;

    if (load_attempted) {
        log_err("the embedded JVM cannot load content twice — restart the frontend");
        return false;
    }
    load_attempted = true;

    enum retro_pixel_format fmt = RETRO_PIXEL_FORMAT_XRGB8888;
    if (!environ_cb(RETRO_ENVIRONMENT_SET_PIXEL_FORMAT, &fmt)) {
        log_err("frontend rejected XRGB8888");
        return false;
    }

    /* System modules: $CODLOADER_LIBDIR, else <system>/codloader. */
    char libdir[1024];
    const char *libdir_env = getenv("CODLOADER_LIBDIR");
    if (libdir_env) {
        snprintf(libdir, sizeof libdir, "%s", libdir_env);
    } else {
        const char *sysdir = NULL;
        if (!environ_cb(RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY, &sysdir) || !sysdir) {
            log_err("no system directory; set $CODLOADER_LIBDIR instead");
            return false;
        }
        snprintf(libdir, sizeof libdir, "%s/codloader", sysdir);
    }

    if (!start_jvm() || !resolve_bridge()) return false;

    jstring jlib  = (*env)->NewStringUTF(env, libdir);
    jstring jpath = (*env)->NewStringUTF(env, game->path);
    jboolean ok = (*env)->CallStaticBooleanMethod(env, bridge_cls, m_load, jlib, jpath);
    (*env)->DeleteLocalRef(env, jlib);
    (*env)->DeleteLocalRef(env, jpath);
    if (describe_exception() || !ok) {
        log_err("failed to boot %s (system modules in %s?)", game->path, libdir);
        return false;
    }

    game_loaded = true;
    memset(prev_pad, 0, sizeof prev_pad);
    memset(dpad_held_frames, 0, sizeof dpad_held_frames);
    return true;
}

bool retro_load_game_special(unsigned game_type, const struct retro_game_info *info,
                             size_t num_info)
{
    (void)game_type; (void)info; (void)num_info;
    return false;
}

void retro_unload_game(void)
{
    /* The JVM stays up (it cannot be torn down and re-created reliably);
     * the app threads keep running until the process exits. */
    game_loaded = false;
}

/* ---- per-frame ---------------------------------------------------------- */

static int16_t pad(unsigned id)
{
    return input_state_cb(0, RETRO_DEVICE_JOYPAD, 0, id);
}

/* D-pad → navigationMovement with keyboard-style auto-repeat:
 * fire on press, then after 15 frames (250 ms) repeat every 4 frames. */
static void dpad(unsigned id, int dx, int dy)
{
    int16_t down = pad(id);
    if (down) {
        int held = dpad_held_frames[id]++;
        if (held == 0 || (held >= 15 && (held - 15) % 4 == 0)) {
            (*env)->CallStaticVoidMethod(env, bridge_cls, m_nav_move, dx, dy);
        }
    } else {
        dpad_held_frames[id] = 0;
    }
    prev_pad[id] = down;
}

/* Edge-triggered button → action on press (and optionally release). */
static bool edge(unsigned id, bool *pressed)
{
    int16_t down = pad(id);
    bool was = prev_pad[id];
    prev_pad[id] = down;
    *pressed = down && !was;
    return !down && was;   /* released */
}

void retro_run(void)
{
    input_poll_cb();

    if (game_loaded && env) {
        bool pressed, released;

        dpad(RETRO_DEVICE_ID_JOYPAD_UP,     0, -1);
        dpad(RETRO_DEVICE_ID_JOYPAD_DOWN,   0,  1);
        dpad(RETRO_DEVICE_ID_JOYPAD_LEFT,  -1,  0);
        dpad(RETRO_DEVICE_ID_JOYPAD_RIGHT,  1,  0);

        released = edge(RETRO_DEVICE_ID_JOYPAD_A, &pressed);   /* trackpad click */
        if (pressed)  (*env)->CallStaticVoidMethod(env, bridge_cls, m_nav_click, JNI_TRUE);
        if (released) (*env)->CallStaticVoidMethod(env, bridge_cls, m_nav_click, JNI_FALSE);

        edge(RETRO_DEVICE_ID_JOYPAD_B, &pressed);               /* Escape / back */
        if (pressed) (*env)->CallStaticVoidMethod(env, bridge_cls, m_send_char, (jchar)27);

        edge(RETRO_DEVICE_ID_JOYPAD_START, &pressed);           /* Enter */
        if (pressed) (*env)->CallStaticVoidMethod(env, bridge_cls, m_send_char, (jchar)10);

        edge(RETRO_DEVICE_ID_JOYPAD_X, &pressed);               /* Space */
        if (pressed) (*env)->CallStaticVoidMethod(env, bridge_cls, m_send_char, (jchar)32);

        released = edge(RETRO_DEVICE_ID_JOYPAD_SELECT, &pressed); /* BlackBerry menu key */
        if (pressed)  (*env)->CallStaticVoidMethod(env, bridge_cls, m_send_key, 4098, JNI_TRUE);
        if (released) (*env)->CallStaticVoidMethod(env, bridge_cls, m_send_key, 4098, JNI_FALSE);

        describe_exception();

        /* frame */
        jintArray arr = (jintArray)(*env)->CallStaticObjectMethod(env, bridge_cls, m_frame);
        if (!describe_exception() && arr) {
            jint *px = (*env)->GetPrimitiveArrayCritical(env, arr, NULL);
            if (px) {
                memcpy(framebuffer, px, sizeof framebuffer);
                (*env)->ReleasePrimitiveArrayCritical(env, arr, px, JNI_ABORT);
            }
            (*env)->DeleteLocalRef(env, arr);
        }

        if ((*env)->CallStaticBooleanMethod(env, bridge_cls, m_exit_requested)) {
            environ_cb(RETRO_ENVIRONMENT_SHUTDOWN, NULL);
        }
        describe_exception();
    }

    video_cb(framebuffer, FB_WIDTH, FB_HEIGHT, FB_WIDTH * sizeof(uint32_t));
    audio_batch_cb(silence, AUDIO_FRAMES_PER_RUN);
}

/* ---- unsupported surface ------------------------------------------------ */

size_t retro_serialize_size(void) { return 0; }
bool retro_serialize(void *data, size_t size)   { (void)data; (void)size; return false; }
bool retro_unserialize(const void *data, size_t size) { (void)data; (void)size; return false; }
void retro_cheat_reset(void) {}
void retro_cheat_set(unsigned index, bool enabled, const char *code)
{
    (void)index; (void)enabled; (void)code;
}
unsigned retro_get_region(void) { return RETRO_REGION_NTSC; }
void *retro_get_memory_data(unsigned id) { (void)id; return NULL; }
size_t retro_get_memory_size(unsigned id) { (void)id; return 0; }

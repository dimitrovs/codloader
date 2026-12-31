/*
 * Minimal libretro frontend used to exercise the codloader core without
 * RetroArch: loads the core, boots a .cod, holds RIGHT briefly, runs ~10
 * seconds of frames and writes the last one to a PPM.
 *
 * Build/run:  make coretest && ./coretest codloader_libretro.so game.cod out.ppm
 * (Part of codloader, GPL-3.0-or-later.)
 */

#include "libretro.h"

#include <dlfcn.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

static char sysdir[1024] = "/tmp";
static uint32_t last_frame[480 * 800];
static unsigned last_w, last_h;
static int frame_no;
static bool shutdown_requested;

static bool env_cb(unsigned cmd, void *data)
{
    switch (cmd) {
    case RETRO_ENVIRONMENT_SET_PIXEL_FORMAT:
        return *(enum retro_pixel_format *)data == RETRO_PIXEL_FORMAT_XRGB8888;
    case RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY:
        *(const char **)data = sysdir;
        return true;
    case RETRO_ENVIRONMENT_SHUTDOWN:
        shutdown_requested = true;
        return true;
    default:
        return false;
    }
}

static void video_cb(const void *data, unsigned w, unsigned h, size_t pitch)
{
    if (!data) return;
    last_w = w; last_h = h;
    for (unsigned y = 0; y < h; y++)
        memcpy(&last_frame[y * w], (const uint8_t *)data + y * pitch, w * 4);
}

static void audio_cb(int16_t l, int16_t r) { (void)l; (void)r; }
static size_t audio_batch_cb(const int16_t *d, size_t n) { (void)d; return n; }
static void input_poll_cb(void) {}

static int16_t input_state_cb(unsigned port, unsigned device, unsigned index, unsigned id)
{
    (void)index;
    if (port != 0 || device != RETRO_DEVICE_JOYPAD) return 0;
    /* hold RIGHT for a few frames mid-run to prove input reaches the app */
    if (id == RETRO_DEVICE_ID_JOYPAD_RIGHT && frame_no >= 420 && frame_no < 425) return 1;
    return 0;
}

int main(int argc, char **argv)
{
    if (argc < 4) {
        fprintf(stderr, "usage: %s <core.so> <game.cod> <out.ppm>\n", argv[0]);
        return 2;
    }
    void *core = dlopen(argv[1], RTLD_NOW);
    if (!core) { fprintf(stderr, "dlopen: %s\n", dlerror()); return 1; }

#define SYM(name) __typeof__(name) *p_##name = (__typeof__(name) *)dlsym(core, #name)
    SYM(retro_set_environment); SYM(retro_set_video_refresh);
    SYM(retro_set_audio_sample); SYM(retro_set_audio_sample_batch);
    SYM(retro_set_input_poll); SYM(retro_set_input_state);
    SYM(retro_init); SYM(retro_api_version); SYM(retro_get_system_info);
    SYM(retro_get_system_av_info); SYM(retro_load_game); SYM(retro_run);
    SYM(retro_unload_game); SYM(retro_deinit);
#undef SYM

    printf("api version: %u\n", p_retro_api_version());
    struct retro_system_info si;
    p_retro_get_system_info(&si);
    printf("core: %s %s (extensions: %s)\n",
           si.library_name, si.library_version, si.valid_extensions);

    p_retro_set_environment(env_cb);
    p_retro_set_video_refresh(video_cb);
    p_retro_set_audio_sample(audio_cb);
    p_retro_set_audio_sample_batch(audio_batch_cb);
    p_retro_set_input_poll(input_poll_cb);
    p_retro_set_input_state(input_state_cb);
    p_retro_init();

    struct retro_game_info game = { .path = argv[2] };
    if (!p_retro_load_game(&game)) {
        fprintf(stderr, "retro_load_game failed\n");
        return 1;
    }
    struct retro_system_av_info av;
    p_retro_get_system_av_info(&av);
    printf("av: %ux%u @ %.0f fps\n", av.geometry.base_width,
           av.geometry.base_height, av.timing.fps);

    for (frame_no = 0; frame_no < 600 && !shutdown_requested; frame_no++) {
        p_retro_run();
        usleep(1000000 / 60);
    }

    FILE *f = fopen(argv[3], "w");
    fprintf(f, "P6\n%u %u\n255\n", last_w, last_h);
    for (unsigned i = 0; i < last_w * last_h; i++) {
        uint32_t p = last_frame[i];
        fputc((p >> 16) & 255, f); fputc((p >> 8) & 255, f); fputc(p & 255, f);
    }
    fclose(f);
    printf("wrote %s (%ux%u, shutdown=%d)\n", argv[3], last_w, last_h, shutdown_requested);

    p_retro_unload_game();
    p_retro_deinit();
    return 0;
}

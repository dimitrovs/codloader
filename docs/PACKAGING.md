# Packaging

codloader ships as two Debian packages built from one source package, plus a
libretro core usable with any libretro frontend (RetroArch et al.).

| Package | Contents |
|---|---|
| `codloader` (arch: all) | `/usr/bin/codloader`, `/usr/share/codloader/codloader.jar`, man page |
| `libretro-codloader` (arch: any) | `/usr/lib/<multiarch>/libretro/codloader_libretro.so`, core info file |

## Building the .debs

```sh
sudo apt install debhelper default-jdk-headless libasm-java
dpkg-buildpackage -us -uc -b
```

The packaged build compiles against Debian's `libasm-java` (instead of the
jars `build.sh` downloads) and produces `../codloader_<ver>_all.deb` and
`../libretro-codloader_<ver>_<arch>.deb`. Runtime dependencies are a JRE
(17+) and `libasm-java`; the libretro core needs only a *headless* JRE since
it renders offscreen.

`debian/source/options` excludes non-distributable material (`cods/`, the
API doc mirror, downloaded jars) from the source package.

## System modules (the "BIOS")

The BlackBerry system modules (`net_rim_cldc.cod` and friends) are
copyrighted and never packaged. The installed `codloader` command looks for
them in:

1. `$CODLOADER_LIBDIR`
2. `~/.local/share/codloader/lib`
3. `/usr/share/codloader/lib`

Copy the `Java/` directory of a BlackBerry 7.1 simulator installation to one
of these locations.

## The libretro core

The core embeds a JVM (found via `dlopen` of `libjvm.so` — `$JAVA_HOME`,
then the usual `/usr/lib/jvm` locations, overridable with `$LIBJVM_PATH`)
and hosts the codloader runtime headlessly. The BlackBerry app runs in real
time on its own threads; each `retro_run` presents the current 480x800
XRGB8888 framebuffer at 60 fps and feeds RetroPad input into the device
event queue.

### Content ("ROMs")

- A single `.cod` file is loaded directly.
- Apps shipped as several modules use a **`.codset` manifest** — a plain
  text file next to the modules:

  ```
  # brickbreaker.codset
  net_rim_device_apps_games_brickbreaker.cod
  net_rim_device_apps_games_brickbreaker480x800Resources_t_r.cod
  overlay=resources_overlay
  ```

  Paths are relative to the manifest; `overlay=` names an optional resource
  overlay directory.

### Firmware

Place the system modules in the frontend's **system directory**:

```
<system>/codloader/net_rim_cldc.cod
<system>/codloader/...
```

(`$CODLOADER_LIBDIR` overrides this, which is handy for development.)

### Input mapping

| RetroPad | BlackBerry |
|---|---|
| D-pad | trackpad movement (with key-repeat) |
| A | trackpad click |
| B | Escape / back |
| Start | Enter |
| X | Space |
| Select | Menu key |

### Development build and smoke test

```sh
make -C libretro                      # needs JDK headers
make -C libretro coretest             # minimal test frontend
CODLOADER_CLASSPATH=out/classes:lib/asm-9.7.1.jar:lib/asm-util-9.7.1.jar \
CODLOADER_LIBDIR=/path/to/simulator/Java \
  libretro/coretest libretro/codloader_libretro.so game.cod /tmp/frame.ppm
```

`$CODLOADER_CLASSPATH` overrides the packaged classpath
(`/usr/share/codloader/codloader.jar` + Debian's ASM jars).

### Known limitations

- One content load per frontend process: a JVM cannot be torn down and
  recreated, so "Load New Core/Content" needs a frontend restart.
- No savestates, no audio (BlackBerry audio shims are silent no-ops).
- The app runs in real time rather than being frame-stepped; fast-forward
  and rewind have no effect on game speed.
